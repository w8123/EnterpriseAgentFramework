import { defineComponent, h, ref } from 'vue'
import { flushPromises, mount } from '@vue/test-utils'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import ElementPlus, { ElMessage, ElMessageBox } from 'element-plus'

const mocks = vi.hoisted(() => ({
  query: {} as Record<string, string>, routeId: 'agent-1', create: vi.fn(), update: vi.fn(), getAgent: vi.fn(),
  context: vi.fn(), save: vi.fn(), copy: vi.fn(), publish: vi.fn(), freshness: vi.fn(), fetchProjects: vi.fn(), push: vi.fn(),
  attachKnowledge: vi.fn(), marketOptions: vi.fn(), systems: vi.fn(), catalog: vi.fn(), review: vi.fn(), latest: vi.fn(), workflowVersions: vi.fn(),
}))
vi.mock('vue-router', () => ({
  useRoute: () => ({ params: { id: mocks.routeId }, query: mocks.query }),
  useRouter: () => ({ push: mocks.push, replace: mocks.push }),
}))
vi.mock('@/api/httpApiMarket', () => ({ marketOptions: mocks.marketOptions }))
vi.mock('@/api/agentBusinessCatalog', () => ({ loadBusinessCatalog: mocks.catalog, listBusinessSystems: mocks.systems }))
vi.mock('@/api/knowledge', () => ({
  attachKnowledgeToAgent: mocks.attachKnowledge,
  getKnowledgeList: vi.fn(),
}))
vi.mock('@/api/model', () => ({ getModelInstances: vi.fn().mockResolvedValue({ data: [] }) }))
vi.mock('@/api/sandbox', () => ({
  getSandboxOptions: vi.fn().mockResolvedValue({ data: {
    environments: [{ id: 'default', name: '测试环境', version: 1, ready: true, lang: ['python', 'javascript'] }],
    canSelect: false, canApprove: false, canGenerate: false,
  } }),
}))
vi.mock('@/api/skill', () => ({
  getAgentSkill: vi.fn().mockResolvedValue({ data: { versions: [] } }),
  listBindableAgentSkillVersions: vi.fn(),
}))
vi.mock('@/api/workflow', () => ({
  createAgent: mocks.create, updateAgent: mocks.update, getAgent: mocks.getAgent,
  getAgentDraftEditContext: mocks.context,
  saveAgentDraftIfUnchanged: mocks.save, copyAgentConfigToDraftIfUnchanged: mocks.copy,
  reviewAgentPublication: mocks.review, publishAgentConfigIfUnchanged: mocks.publish, searchWorkflows: vi.fn(), listWorkflowVersions: mocks.workflowVersions,
}))
vi.mock('@/api/agentWorkflowFreshness', () => ({
  getAgentWorkflowFreshness: mocks.freshness, publishLatestAgentWorkflowVersions: mocks.latest,
  agentWorkflowFreshnessFailure: () => '更新失败', formatWorkflowVersionLabel: (v: string) => v,
}))
vi.mock('@/store/project', () => ({
  useProjectStore: () => ({ fetchProjects: mocks.fetchProjects, currentProjectId: 12, currentProjectCode: 'orders' }),
}))
vi.mock('@/auth/platformSession', () => ({ platformSessionId: ref('session-test'), platformSessionUser: ref({ userId: 7, username: 'operator',
  permissions: ['agent:read', 'agent:write', 'agent:publish'], permissionGrants: [
    { permissionCode: 'agent:write', scopeType: 'INDEPENDENT', scopeValue: '*' },
    { permissionCode: 'agent:read', scopeType: 'PROJECT', scopeValue: 'orders' },
    { permissionCode: 'agent:write', scopeType: 'PROJECT', scopeValue: 'orders' },
    { permissionCode: 'agent:publish', scopeType: 'PROJECT', scopeValue: 'orders' },
  ] }) }))

import { getModelInstances } from '@/api/model'
import * as modelAccess from '@/auth/modelCatalogAccess'
import { modelSelectionSummary, versionModelSelection } from './agentModelSelection'
import AgentBasicSection from './AgentBasicSection.vue'
import AgentBusinessSection from './AgentBusinessSection.vue'
import AgentWorkflowSection from './AgentWorkflowSection.vue'
import { defaultWorkflowPolicy } from './workflowPolicies'
import { provideAgentEditor, useAgentEditor } from './useAgentEditor'

const draft = {
  id: 4, agentId: 'agent-1', versionNo: 1, status: 'DRAFT',
  systemPrompt: '原始草稿', modelInstanceId: 'model-1', maxPlanSteps: 6, maxWorkflowCalls: 4,
  maxReplans: 2, totalTimeoutMs: 300000, workflowTimeoutMs: 180000, pageBridgeTimeoutMs: 30000,
  parallelReadOnly: true, policyProfile: 'STANDARD', toolCatalogMode: 'ALLOW_LIST', configJson: '{}',
  tools: [], skills: [], remoteAgents: [],
}
let editor: ReturnType<typeof useAgentEditor>
let wrapper: ReturnType<typeof mount> | undefined

async function mountEditor(withDialog: boolean | 'business' | 'workflow' = false) {
  wrapper = mount(defineComponent({
    setup() {
      editor = useAgentEditor()
      provideAgentEditor(editor)
      return () => withDialog === 'business' ? h(AgentBusinessSection) : withDialog === 'workflow'
        ? h(AgentWorkflowSection) : withDialog ? h(AgentBasicSection) : h('div')
    },
  }), {
    global: {
      plugins: withDialog ? [ElementPlus] : [],
      stubs: {
        AppDialog: {
          props: ['modelValue'],
          template: '<section v-if="modelValue"><slot /><footer><slot name="footer" /></footer></section>',
        },
      },
    },
  })
  await flushPromises()
}

beforeEach(() => {
  vi.clearAllMocks()
  mocks.systems.mockResolvedValue({ data: [] })
  mocks.query = {}
  mocks.routeId = 'agent-1'
  mocks.fetchProjects.mockResolvedValue([{ id: 12, projectCode: 'orders' }])
  mocks.getAgent.mockResolvedValue({ data: { id: 'agent-1', name: '订单助手', keySlug: 'orders-agent',
    projectId: 12, projectCode: 'orders', visibility: 'PROJECT', enabled: true } })
  mocks.review.mockResolvedValue({ data: { revision: 'a'.repeat(64), workflowVersions: { orders: 42 } } })
  mocks.context.mockResolvedValue({ data: { agentId: 'agent-1', projectId: 12, projectCode: 'orders',
    revision: 'a'.repeat(64), base: draft } })
  mocks.freshness.mockResolvedValue({ data: { tools: [] } })
  mocks.update.mockResolvedValue({ data: {} })
  mocks.create.mockResolvedValue({ data: { id: 'created-agent' } })
  mocks.push.mockResolvedValue(undefined)
})

afterEach(() => { wrapper?.unmount(); wrapper = undefined; vi.restoreAllMocks() })

describe('Agent 编辑工作区', () => {
  it('限定模型随草稿保存回读，默认模型独立记录，切换全部和固定后不残留列表', async () => {
    const policy = { mode: 'LIMITED' as const, modelInstanceIds: ['model-1', 'model-2'] }
    const base = { ...draft, configJson: JSON.stringify({ other: 13, modelSelection: policy }) }
    mocks.context.mockResolvedValueOnce({ data: { revision: 'a'.repeat(64), base } })
    await mountEditor()
    expect(editor.supervisor.modelSelection).toEqual(policy)
    expect(editor.hasChanges.value).toBe(false)
    expect(modelSelectionSummary(versionModelSelection(base.configJson))).toBe('限定 2 个')
    editor.supervisor.modelInstanceId = 'model-2'
    expect(editor.hasChanges.value).toBe(true)
    mocks.save.mockResolvedValueOnce({ data: { revision: 'b'.repeat(64), base: { ...base, modelInstanceId: 'model-2' } } })
    expect(await editor.saveDraft()).toBe(true)
    const body = mocks.save.mock.calls[0][2]
    expect(body.modelInstanceId).toBe('model-2')
    expect(JSON.parse(body.configJson)).toEqual({ other: 13, modelSelection: policy })
    expect(editor.hasChanges.value).toBe(false)
    editor.supervisor.modelSelection = { mode: 'ALL', modelInstanceIds: [] }
    expect(editor.hasChanges.value).toBe(true)
    expect(JSON.parse(editor.buildConfigDraft().configJson!)).toEqual({ other: 13, modelSelection: { mode: 'ALL' } })
    editor.supervisor.modelSelection = { mode: 'FIXED', modelInstanceIds: [] }
    expect(JSON.parse(editor.buildConfigDraft().configJson!)).toEqual({ other: 13, modelSelection: { mode: 'FIXED' } })
  })

  it('会话压缩只读写正式 memory 字段，保留其他扩展配置', async () => {
    mocks.context.mockResolvedValueOnce({ data: { revision: 'a'.repeat(64), base: {
      ...draft, configJson: JSON.stringify({ memory: { compactionEnabled: true, other: 1 } }),
      memory: { sessionMemoryEnabled: true, sessionCompactionEnabled: false },
    } } })
    await mountEditor()
    expect(editor.memoryPolicy.sessionCompactionEnabled).toBe(false)
    editor.memoryPolicy.sessionCompactionEnabled = true
    const payload = editor.buildConfigDraft()
    expect(payload.memory?.sessionCompactionEnabled).toBe(true)
    expect(JSON.parse(payload.configJson!).memory).toEqual({ other: 1 })
  })

  it('未配置选模时保留实例路由，变更默认模型后写入固定策略，拒绝不完整或未知的策略', async () => {
    await mountEditor()
    expect(editor.supervisor.modelSelection.mode).toBe('FIXED')
    expect(JSON.parse(editor.buildConfigDraft().configJson!)).not.toHaveProperty('modelSelection')
    editor.supervisor.modelInstanceId = 'model-2'
    expect(JSON.parse(editor.buildConfigDraft().configJson!).modelSelection).toEqual({ mode: 'FIXED' })
    editor.supervisor.modelSelection = { mode: 'LIMITED', modelInstanceIds: ['model-1'] }
    expect(() => editor.buildConfigDraft()).toThrow('至少选择两个')
    editor.supervisor.modelSelection.modelInstanceIds.push('model-3')
    expect(() => editor.buildConfigDraft()).toThrow('选择默认模型')
    editor.supervisor.modelSelection.modelInstanceIds.push('model-3')
    expect(() => editor.buildConfigDraft()).toThrow('无法识别')
    editor.supervisor.modelSelection = versionModelSelection('{"modelSelection":{"mode":"NEW_MODE"}}')
    expect(() => editor.buildConfigDraft()).toThrow('无法识别')
    editor.supervisor.modelSelection = { mode: 'ALL', modelInstanceIds: [] }
    editor.supervisor.engineProfile = 'external'
    expect(() => editor.buildConfigDraft()).toThrow('固定')
  })

  it('候选列表按模型状态、项目和能力筛选，已失效的限定项不能保存或自动扩展', async () => {
    vi.spyOn(modelAccess, 'canLoadModelCatalog').mockReturnValue(true)
    const model = { id: 'model-1', status: 'ACTIVE', modelType: 'LLM' }
    vi.mocked(getModelInstances).mockResolvedValueOnce({ data: [
      model, { ...model, id: 'vision', projectCode: 'orders', capabilities: ['chat', 'vision', 'tools'] },
      { ...model, id: 'text', capabilities: ['chat'], capabilitySources: { vision: 'DISABLED' } },
      { ...model, id: 'other-project', projectCode: 'hr' },
      { ...model, id: 'disabled', status: 'INACTIVE' }, { ...model, id: 'embed', modelType: 'EMBEDDING' },
      { ...model, id: 'decision', capabilityMode: 'DECISION' },
      { ...model, id: 'no-chat', capabilitySources: { chat: 'DISABLED' } },
      { ...model, id: 'no-tools', capabilitySources: { tools: 'UNSUPPORTED' } },
    ] } as never)
    await mountEditor()
    expect(editor.recommendedModels.value.map(model => model.id)).toEqual(['model-1', 'vision', 'text', 'no-tools'])
    editor.useProjectCapabilities.value = true
    Object.assign(editor.sandboxConfig, { enabled: true, readFiles: true, visionEnabled: true })
    expect(editor.recommendedModels.value.map(model => model.id)).toEqual(['vision', 'model-1'])
    editor.supervisor.modelSelection = { mode: 'ALL', modelInstanceIds: [] }
    expect(editor.recommendedModels.value.map(model => model.id)).toEqual(['vision'])
    editor.sandboxConfig.visionEnabled = false
    expect(editor.recommendedModels.value.map(model => model.id)).toEqual(['vision'])
    editor.supervisor.modelSelection = { mode: 'LIMITED', modelInstanceIds: ['model-1', 'text'] }
    expect(editor.recommendedModels.value.map(model => model.id)).toEqual(['vision'])
    expect(() => editor.buildConfigDraft()).toThrow('不可用')
    expect(editor.supervisor.modelSelection.modelInstanceIds).toEqual(['model-1', 'text'])
  })

  it('主引擎只保存授权方案 ID，项目切换隔离选项，清空后不带入旧引擎绑定', async () => {
    const engine = { id: 'standard', label: '通用规划', engine: 'PLATFORM_MODEL' }
    mocks.context.mockResolvedValueOnce({ data: { agentId: 'agent-1', projectId: 12, projectCode: 'orders',
      revision: 'a'.repeat(64), base: { ...draft, configJson: '{"engineProfile":"standard","engineBinding":"old","other":1}' },
      engineProfiles: [engine] } })
    await mountEditor()
    expect(editor.engineProfiles.value).toEqual([engine])
    expect(editor.supervisor.engineProfile).toBe('standard')
    expect(editor.hasChanges.value).toBe(false)
    expect(JSON.parse(editor.buildConfigDraft().configJson!)).toEqual({ engineProfile: 'standard', other: 1 })
    editor.form.projectId = 13
    expect(editor.engineProfiles.value).toEqual([])
    editor.form.projectId = 12
    expect(editor.engineProfiles.value).toEqual([engine])
    editor.supervisor.interactivePlanner = 'other'
    expect(() => editor.buildConfigDraft()).toThrow('不能与交互式查询引擎同时启用')
    editor.supervisor.engineProfile = ''
    expect(JSON.parse(editor.buildConfigDraft().configJson!)).toEqual({ interactivePlanner: 'other', other: 1 })
  })

  it('已有挂载保留普通工具，策略跟随流程而非位置，移除和重新挂载恢复默认策略', async () => {
    const tools = ['list', 'detail'].map(workflowId => ({ workflowId, toolName: workflowId, riskLevel: 'READ', enabled: true }))
    const policy = { ...defaultWorkflowPolicy(), mode: 'SMART', routing: 'REQUIRED', maxExtraCalls: 0 }
    mocks.context.mockResolvedValueOnce({ data: { projectId: 12, projectCode: 'orders', revision: 'a'.repeat(64),
      base: { ...draft, tools, configJson: JSON.stringify({ workflowPolicies: { detail: policy } }) } } })
    await mountEditor('workflow')
    editor.showConfigSection('workflows')
    await flushPromises()
    const fields = wrapper!.findAll('.workflow-policy')
    expect(fields).toHaveLength(2)
    expect(fields[0].text()).toContain('普通工具')
    expect(fields[1].text()).toContain('智能执行')
    expect(wrapper!.findAllComponents({ name: 'ElSwitch' })[1].props('disabled')).toBe(true)
    expect(editor.hasChanges.value).toBe(false)
    const config = () => JSON.parse(editor.buildConfigDraft().configJson!)
    expect(config().workflowPolicies).toEqual({ detail: policy })
    fields[0].getComponent({ name: 'ElSelect' }).vm.$emit('update:modelValue', 'SMART')
    await flushPromises()
    const select = fields[0].findAllComponents({ name: 'ElSelect' })
    select[1].vm.$emit('update:modelValue', 'REQUIRED')
    expect(editor.workflowPolicies.value.list.routing).toBe('AUTO')
    select[1].vm.$emit('update:modelValue', 'PREFER')
    select[2].vm.$emit('update:modelValue', 'AGENT_READ')
    expect(editor.hasChanges.value).toBe(true)
    editor.moveGeneralWorkflowTool(0, 1)
    expect(config().workflowPolicies).toMatchObject({ detail: policy, list: { routing: 'PREFER', scope: 'AGENT_READ' } })
    editor.removeWorkflowToolById('list')
    expect(config().workflowPolicies).toEqual({ detail: policy })
    editor.removeWorkflowToolById('detail')
    expect(config().workflowPolicies).toBeUndefined()
    editor.publishedWorkflows.value = [{ id: 'detail', keySlug: 'detail', name: '订单明细' }]
    mocks.workflowVersions.mockResolvedValueOnce({ data: [] })
    editor.workflowPickerVisible.value = true
    editor.workflowPickerSelection.value = ['detail']
    await editor.applyWorkflowPickerSelection()
    expect(editor.workflowPolicies.value.detail).toEqual(defaultWorkflowPolicy())
  })

  it('保存前拒绝重复的必用流程、停用必用流程、超限与非整数决策预算', async () => {
    await mountEditor()
    editor.workflowTools.value = ['find', 'check'].map(workflowId => ({ workflowId, toolName: workflowId, riskLevel: 'READ' }))
    editor.workflowPolicies.value = {
      find: { ...defaultWorkflowPolicy(), routing: 'REQUIRED' },
      check: { ...defaultWorkflowPolicy(), routing: 'REQUIRED', mode: 'SMART' },
    }
    expect(editor.buildConfigDraft).toThrow('只能将一个 Workflow')
    const check = editor.workflowPolicies.value.check
    check.routing = 'AUTO'
    editor.workflowTools.value[0].enabled = false
    expect(editor.buildConfigDraft).toThrow('已停用')
    editor.workflowTools.value[0].enabled = true
    for (const max of [0, 21, 2.5]) {
      check.maxDecisions = max
      expect(editor.buildConfigDraft).toThrow('决策上限')
    }
    check.maxDecisions = 20
    for (const max of [-1, 11, 2.5]) {
      check.maxExtraCalls = max
      expect(editor.buildConfigDraft).toThrow('额外调用上限')
    }
    check.maxExtraCalls = 10
    expect(editor.buildConfigDraft).not.toThrow()
  })

  it('交互式查询只保存方案 ID，跟随默认时移除字段，冲突后保留草稿和修订', async () => {
    const profile = { id: 'quick', label: '快速查询', engine: 'CODEX_CLI', defaultRoute: true,
      maxRequests: 4, maxInputTokens: 16000, maxOutputTokens: 1024, timeoutMs: 10000 }
    const extra = { policy: { permissionRoles: { query: ['reader'] } }, extension: { enabled: true } }
    const base = { ...draft, configJson: JSON.stringify(extra) }
    const context = { agentId: 'agent-1', projectId: 12, projectCode: 'orders', revision: 'a'.repeat(64),
      base, plannerProfiles: [profile] }
    mocks.context.mockResolvedValueOnce({ data: context })
    await mountEditor()
    expect(editor.plannerProfiles.value).toEqual([profile])
    expect(editor.supervisor.interactivePlanner).toBe('')
    expect(editor.hasChanges.value).toBe(false)
    editor.supervisor.interactivePlanner = 'quick'
    expect(editor.hasChanges.value).toBe(true)
    const configJson = editor.buildConfigDraft().configJson!
    expect(JSON.parse(configJson)).toEqual({ ...extra, interactivePlanner: 'quick' })
    mocks.save.mockRejectedValueOnce({ response: { data: { code: 'AGENT_DRAFT_CHANGED' } } })
    expect(await editor.handleSave()).toBe(false)
    expect(editor.hasChanges.value).toBe(true)
    expect(editor.supervisor.interactivePlanner).toBe('quick')
    mocks.save.mockResolvedValueOnce({ data: { ...context, revision: 'b'.repeat(64), plannerProfiles: [],
      base: { ...base, configJson } } })
    expect(await editor.handleSave()).toBe(true)
    expect(mocks.save.mock.calls[1][1]).toBe(context.revision)
    expect(mocks.save.mock.calls[1][2].configJson).toBe(configJson)
    expect(editor.plannerProfiles.value).toEqual([])
    expect(editor.hasChanges.value).toBe(false)
    expect(JSON.parse(editor.buildConfigDraft().configJson!).interactivePlanner).toBe('quick')
    editor.supervisor.interactivePlanner = ''
    expect(JSON.parse(editor.buildConfigDraft().configJson!)).toEqual(extra)
    expect(editor.hasChanges.value).toBe(true)
  })

  it('切换所属项目即隐藏原项目授权方案，切回后恢复，旧方案不被自动覆盖', async () => {
    const profile = { id: 'local', label: '只读查询', engine: 'CODEX_CLI', defaultRoute: false,
      maxRequests: 4, maxInputTokens: 16000, maxOutputTokens: 1024, timeoutMs: 10000 }
    mocks.context.mockResolvedValueOnce({ data: { agentId: 'agent-1', projectId: 12, projectCode: 'orders',
      revision: 'a'.repeat(64), base: { ...draft, configJson: '{"interactivePlanner":"local"}' },
      plannerProfiles: [profile] } })
    mocks.fetchProjects.mockResolvedValueOnce([{ id: 12, projectCode: 'orders' }, { id: 13, projectCode: 'second' }])
    await mountEditor()
    editor.form.projectId = 13
    await editor.handleProjectChange(13)
    expect(editor.plannerProfiles.value).toEqual([])
    expect(editor.supervisor.interactivePlanner).toBe('local')
    editor.form.projectId = 12
    await editor.handleProjectChange(12)
    expect(editor.plannerProfiles.value).toEqual([profile])
    expect(editor.hasChanges.value).toBe(false)
  })

  it('线上未固定所属项目范围时提示重新发布，关闭所属项目能力的版本不误报', async () => {
    const active = { ...draft, id: 2, status: 'ACTIVE', toolCatalogMode: 'PROJECT_CAPABILITIES' }
    mocks.context.mockResolvedValueOnce({ data: { revision: 'b'.repeat(64), base: draft, active } })
    await mountEditor('business')
    editor.showConfigSection('business')
    await flushPromises()
    expect(wrapper!.text()).toContain('未固定本项目能力')
    expect(wrapper!.text()).toContain('核对范围后重新发布')
    expect(wrapper!.text()).not.toContain('动态授权')
    wrapper!.unmount()
    mocks.context.mockResolvedValueOnce({ data: { revision: 'c'.repeat(64), base: draft,
      active: { ...active, configJson: '{"businessDiscovery":{"sourceVersion":2,"ownerEnabled":false}}' } } })
    await mountEditor('business')
    editor.showConfigSection('business')
    await flushPromises()
    expect(wrapper!.text()).not.toContain('未固定本项目能力')
  })

  it('拒绝非正式模块规则，禁止静默回退到项目全部', async () => {
    const scope = { mode: 'CUSTOM', projectCode: 'orders', modules: { 'module:orders': 'ALL', 'group:19': 'READ' } }
    mocks.context.mockResolvedValueOnce({ data: { revision: 'b'.repeat(64), base: {
      ...draft, toolCatalogMode: 'PROJECT_CAPABILITIES', configJson: JSON.stringify({ businessDiscovery: { scope } }),
    } } })
    mocks.fetchProjects.mockResolvedValueOnce([{ id: 12, projectCode: 'orders' }])
    mocks.catalog.mockResolvedValue({ data: { opened: true, modulesComplete: true, items: [] } })
    await mountEditor('business')
    editor.showConfigSection('business')
    await flushPromises()
    expect(wrapper!.text()).toContain('业务能力配置无效，请联系应用维护者修正。原选择已保留。')
    expect(() => editor.buildConfigDraft()).toThrow('业务能力范围')
  })

  it('能力管理按需读取目录，排除、停用和跨项目切换后原项目规则仍可恢复', async () => {
    const scope = { mode: 'CUSTOM', projectCode: 'orders', modules: { 'project-module:orders': 'ALL' } }
    mocks.context.mockResolvedValueOnce({ data: { revision: 'b'.repeat(64), base: {
      ...draft, toolCatalogMode: 'PROJECT_CAPABILITIES', configJson: JSON.stringify({ businessDiscovery: { scope } }),
    } } })
    mocks.fetchProjects.mockResolvedValueOnce([{ id: 12, projectCode: 'orders' }, { id: 13, projectCode: 'another' }])
    const item = { name: 'find', title: '查询订单', type: 'CAPABILITY', key: 'CAPABILITY:orders:find',
      groups: { 'project-module:orders': '订单', 'module:orders': '历史接入分组', 'group:1': '历史分类' }, readOnly: true, approval: false }
    mocks.catalog.mockResolvedValue({ data: { opened: true, modulesComplete: true, items: [item] } })
    await mountEditor('business')
    expect(mocks.catalog).not.toHaveBeenCalled()
    editor.showConfigSection('business')
    await flushPromises()
    expect(mocks.catalog).toHaveBeenCalledTimes(1)
    expect(mocks.catalog.mock.calls[0][0].agentId).toBe('orders-agent')
    expect(wrapper!.text()).toContain('随模块')
    expect(wrapper!.text()).not.toContain('历史接入分组')
    expect(wrapper!.text()).not.toContain('历史分类')
    await wrapper!.get('.record .name input[type="checkbox"]').setValue(false)
    expect(wrapper!.text()).toContain('已排除')
    editor.useProjectCapabilities.value = false
    await flushPromises()
    expect(editor.buildConfigDraft().toolCatalogMode).toBe('ALLOW_LIST')
    expect(JSON.parse(editor.buildConfigDraft().configJson!).businessDiscovery.scope.exclude).toEqual([item.key])
    editor.useProjectCapabilities.value = true
    await editor.handleProjectChange(13)
    expect(() => editor.buildConfigDraft()).toThrow('能力范围与当前项目不匹配')
    await editor.handleProjectChange(12)
    expect(JSON.parse(editor.buildConfigDraft().configJson!).businessDiscovery.scope.exclude).toEqual([item.key])
  })

  it('切回原范围保留固定工具，重新选择后普通全选仍不包含真实写入', async () => {
    const key = 'CAPABILITY:orders:close'
    const token = 'f'.repeat(64)
    const scope = { mode: 'CUSTOM', projectCode: 'orders', modules: { 'project-module:order': 'ALL' }, pins: {} }
    mocks.context.mockResolvedValueOnce({ data: { revision: 'a'.repeat(64), base: {
      ...draft, toolCatalogMode: 'PROJECT_CAPABILITIES', configJson: JSON.stringify({ businessDiscovery: { scope } }),
    } } })
    const item = { key, name: 'close', title: '关闭订单', type: 'CAPABILITY', groups: { 'project-module:order': '订单' },
      readOnly: false, approval: true, versions: [token] }
    mocks.catalog.mockResolvedValue({ data: { opened: true, modulesComplete: true, items: [item] } })
    await mountEditor('business')
    editor.showConfigSection('business')
    await flushPromises()
    const mode = wrapper!.getComponent({ name: 'ElSegmented' })
    mode.vm.$emit('change', 'OFF')
    await flushPromises()
    mode.vm.$emit('change', 'CUSTOM')
    await flushPromises()
    expect(JSON.parse(editor.buildConfigDraft().configJson!).businessDiscovery.scope).toEqual(scope)
    expect(wrapper!.get('.record .name input').attributes('disabled')).toBeDefined()
    expect(wrapper!.text()).not.toContain('项写入到草稿')
    await wrapper!.findAll('button').find(b => b.text().includes('按当前目录重新选择'))!.trigger('click')
    expect(wrapper!.get('.record.header input').attributes('disabled')).toBeDefined()
    expect(wrapper!.text()).toContain('添加 1 项写入到草稿')
    await wrapper!.get('.record .name input').setValue(true)
    const after = JSON.parse(editor.buildConfigDraft().configJson!).businessDiscovery.scope
    expect(after.pins).toBeUndefined()
    expect(after.include).toEqual([key])
    expect(after.writes).toEqual({ [key]: token })
  })

  it('已发布的项目范围改为自定义时保留有效的固定只读，不带入新操作或失效版本', async () => {
    const token = 'd'.repeat(64)
    const read = { key: 'CAPABILITY:orders:list', name: 'list', title: '订单列表', type: 'CAPABILITY',
      groups: { 'project-module:orders': '订单' }, readOnly: true, approval: false, versions: [token] }
    const changed = { ...read, key: 'CAPABILITY:orders:changed', versions: ['b'.repeat(64)] }
    const added = { ...read, key: 'CAPABILITY:orders:added' }
    const write = { ...read, key: 'CAPABILITY:orders:close', readOnly: false, approval: true }
    const scope = { mode: 'ALL', follow: 'READ', projectCode: 'orders', pins: { [read.key]: [token], [changed.key]: [token] } }
    mocks.context.mockResolvedValueOnce({ data: { revision: 'b'.repeat(64), base: {
      ...draft, toolCatalogMode: 'PROJECT_CAPABILITIES', configJson: JSON.stringify({ businessDiscovery: { scope } }),
    } } })
    mocks.catalog.mockResolvedValue({ data: { opened: true, modulesComplete: true, items: [read, added, changed, write] } })
    await mountEditor('business')
    editor.showConfigSection('business')
    await flushPromises()
    const current = () => JSON.parse(editor.buildConfigDraft().configJson!).businessDiscovery.scope
    const segment = wrapper!.getComponent({ name: 'ElSegmented' })
    segment.vm.$emit('change', 'CUSTOM')
    await flushPromises()
    expect(current().include).toEqual([read.key])
    expect(current().pins).toBeUndefined()
    await wrapper!.findAll('button').find(b => b.text().includes('添加 1 项写入到草稿'))!.trigger('click')
    expect(current().include).toEqual([read.key, write.key])
    expect(current().writes).toEqual({ [write.key]: token })
    await wrapper!.findAll('button').find(b => b.text().includes('撤回本次添加'))!.trigger('click')
    expect(current().include).toEqual([read.key])
    segment.vm.$emit('change', 'ALL')
    await flushPromises()
    segment.vm.$emit('change', 'CUSTOM')
    await flushPromises()
    expect(current().include).toEqual([read.key])
  })

  it('自定义按模块和搜索跨页批量加入写入，撤回仅还原本次编辑，保留排除和原版本', async () => {
    const token = 'd'.repeat(64)
    const writes = Array.from({ length: 19 }, (_, i) => ({
      key: 'CAPABILITY:orders:close' + i, name: 'close' + i, title: '关闭订单 ' + i, type: 'CAPABILITY',
      groups: { 'project-module:orders': '订单' }, readOnly: false, approval: i % 2 === 0, versions: [token],
    }))
    const scope = { mode: 'CUSTOM', projectCode: 'orders', modules: { 'project-module:orders': 'ALL' },
      include: [writes[0].key], writes: { [writes[0].key]: token }, exclude: [writes[1].key] }
    mocks.context.mockResolvedValueOnce({ data: { revision: 'b'.repeat(64), base: {
      ...draft, toolCatalogMode: 'PROJECT_CAPABILITIES', configJson: JSON.stringify({ businessDiscovery: { scope } }),
    } } })
    const items = [...writes, { ...writes[0], name: 'issue', title: '订单开票', key: 'CAPABILITY:orders:issue' },
      { ...writes[0], key: 'CAPABILITY:orders:after', groups: { 'project-module:service': '售后' } }]
    mocks.catalog.mockResolvedValue({ data: { opened: true, modulesComplete: true, items } })
    await mountEditor('business')
    editor.showConfigSection('business')
    await flushPromises()
    const current = () => JSON.parse(editor.buildConfigDraft().configJson!).businessDiscovery.scope
    const click = async (label: string) => {
      await wrapper!.findAll('button').find(button => button.text().includes(label))!.trigger('click')
      await flushPromises()
    }
    await click('订单')
    await wrapper!.get('.filters .search input').setValue('关闭')
    expect(wrapper!.text()).toContain('需项目审批 9 项，无需项目审批 8 项')
    expect(wrapper!.text()).toContain('已排除 1 项')
    await click('添加 17 项写入到草稿')
    expect(current().include).toEqual(writes.filter((_, i) => i !== 1).map(row => row.key))
    expect(Object.keys(current().writes)).toEqual(current().include)
    expect(current().exclude).toEqual(scope.exclude)
    await wrapper!.get('.filters .search input').setValue('开票')
    await click('撤回本次添加')
    expect(current()).toMatchObject(scope)
    expect(current().writes).toEqual(scope.writes)
    await click('添加 1 项写入到草稿')
    await wrapper!.get('.record .name input').setValue(false)
    expect(wrapper!.text()).not.toContain('撤回本次添加')
    expect(current().exclude).toEqual([...scope.exclude, 'CAPABILITY:orders:issue'])
    const mode = wrapper!.getComponent({ name: 'ElSegmented' })
    mode.vm.$emit('change', 'ALL')
    await flushPromises()
    expect(wrapper!.text()).not.toContain('项写入到草稿')
    expect(wrapper!.get('.record').text()).toContain('能力名称')
    expect(mocks.save).not.toHaveBeenCalled()
    expect(mocks.publish).not.toHaveBeenCalled()
  })

  it('跨项目写入不能代替所属项目的自定义选择', async () => {
    mocks.catalog.mockResolvedValue({ data: { opened: true, modulesComplete: true, items: [] } })
    await mountEditor('business')
    editor.showConfigSection('business')
    await flushPromises()
    const linked = wrapper!.get('.write-requests')
    linked.getComponent({ name: 'ElInputNumber' }).vm.$emit('update:modelValue', 12)
    await linked.get('input[placeholder="项目编码"]').setValue('ORDERS')
    await linked.get('.ref-field input').setValue('orders:close')
    await linked.get('button').trigger('click')
    expect(linked.get('[role="alert"]').text()).toContain('逐项勾选或按筛选结果批量添加')
    expect(JSON.parse(editor.entryConfigText.value).businessDiscovery?.writeRequests).toBeUndefined()
  })

  it('退出能力管理时终止目录请求，员工预览失败后不显示先前员工的结果', async () => {
    mocks.context.mockResolvedValueOnce({ data: { revision: 'c'.repeat(64), base: {
      ...draft, toolCatalogMode: 'PROJECT_CAPABILITIES', configJson: '{"businessDiscovery":{"strategy":"AUTO"}}',
    } } })
    const row = { name: 'find', title: '查询订单', type: 'CAPABILITY', key: 'CAPABILITY:orders:find',
      groups: {}, readOnly: true, approval: false }
    const data = { opened: true, canPreview: true, maxBytes: 16384, modulesComplete: true, items: [row] }
    mocks.catalog.mockResolvedValue({ data })
    await mountEditor('business')
    editor.showConfigSection('business')
    await flushPromises()
    await wrapper!.findAll('button').find(b => b.text().includes('员工预览'))!.trigger('click')
    const id = wrapper!.get('.employee input')
    await id.setValue('first')
    mocks.catalog.mockResolvedValueOnce({ data: { ...data, items: [{ ...row, bytes: 42 }] } })
    await id.trigger('keydown.enter')
    await flushPromises()
    expect(wrapper!.text()).toContain('员工可用 1 项')
    mocks.catalog.mockRejectedValueOnce({ response: { status: 404 } })
    await id.setValue('second')
    await id.trigger('keydown.enter')
    await flushPromises()
    expect(wrapper!.text()).toContain('找不到该项目下已同步的员工')
    expect(wrapper!.text()).not.toContain('员工可用')
    mocks.catalog.mockImplementationOnce(() => new Promise(() => {}))
    await id.trigger('keydown.enter')
    const signal = mocks.catalog.mock.calls[mocks.catalog.mock.calls.length - 1][1]
    editor.showConfigSection('decision')
    await flushPromises()
    expect(signal.aborted).toBe(true)
    expect(editor.hasChanges.value).toBe(false)
  })

  it('编辑从对话与决策开始，跨分区保留同一份输入，保存成功后才切换调试版本', async () => {
    await mountEditor()
    expect(editor.activeSection.value).toBe('config')
    expect(editor.activeConfigSection.value).toBe('decision')
    expect(editor.hasChanges.value).toBe(false)
    const revision = editor.debugRevision.value
    editor.supervisor.systemPrompt = '按订单号查询'
    for (const key of ['executor', 'middleware', 'suggestions', 'decision'] as const) {
      editor.showConfigSection(key)
      expect(editor.activeConfigSection.value).toBe(key)
      expect(editor.hasChanges.value).toBe(true)
    }
    expect(editor.buildConfigDraft().systemPrompt).toBe('按订单号查询')
    expect(editor.debugRevision.value).toBe(revision)
    mocks.save.mockResolvedValue({ data: { revision: 'b'.repeat(64), base: draft } })
    await editor.handleSave()
    expect(editor.activeSection.value).toBe('config')
    expect(editor.hasChanges.value).toBe(false)
    expect(editor.debugRevision.value).toBe(revision + 1)
  })

  it('新建直接配置，首次保存时补齐基本信息并保留当前标签', async () => {
    mocks.routeId = 'new'
    mocks.context.mockResolvedValueOnce({ data: { revision: 'c'.repeat(64), base: null } })
    mocks.save.mockResolvedValueOnce({ data: { revision: 'd'.repeat(64), base: draft } })
    await mountEditor()
    expect(editor.activeConfigSection.value).toBe('decision')
    expect(editor.basicDialog.value).toBeNull()
    expect(editor.slugEditable.value).toBe(true)
    editor.supervisor.systemPrompt = '核对采购订单'
    editor.showConfigSection('workflows')
    expect(await editor.handleSave()).toBe(false)
    expect(editor.basicDialog.value).toBe('save')
    expect(editor.activeConfigSection.value).toBe('workflows')
    expect(mocks.create).not.toHaveBeenCalled()
    editor.basicDialog.value = null
    editor.form.name = '订单助手'
    editor.form.keySlug = 'orders'
    expect(await editor.handleSave()).toBe(true)
    expect(mocks.save).toHaveBeenCalledWith('created-agent', 'c'.repeat(64), expect.objectContaining({ systemPrompt: '核对采购订单' }), expect.objectContaining({ allowedRoles: expect.any(Array) }))
    expect(mocks.push).toHaveBeenCalledWith('/agent/created-agent/edit?section=workflows')
    expect(editor.slugEditable.value).toBe(false)
    expect(editor.hasChanges.value).toBe(false)
  })

  it('基本信息弹窗可取消，补齐后保留角色和工作要求并继续保存', async () => {
    mocks.query = { projectId: '12', projectCode: 'orders' }
    mocks.routeId = 'new'
    mocks.context.mockResolvedValueOnce({ data: { revision: 'c'.repeat(64), base: null } })
    mocks.save.mockResolvedValueOnce({ data: { revision: 'd'.repeat(64), base: draft } })
    await mountEditor(true)
    editor.supervisor.systemPrompt = '仅处理本项目订单'
    editor.showConfigSection('basic')
    await flushPromises()
    await wrapper!.get('input[placeholder="如：合同审核助手"]').setValue('放弃输入')
    await wrapper!.get('footer button').trigger('click')
    expect(editor.form.name).toBe('')
    expect(editor.basicDialog.value).toBeNull()
    await editor.handleSave()
    await flushPromises()
    await wrapper!.get('input[placeholder="如：合同审核助手"]').setValue('订单助手')
    await wrapper!.get('input[placeholder="如 contract-review"]').setValue('order-agent')
    const role = wrapper!.get('.el-input-tag input')
    await role.setValue('采购主管')
    await role.trigger('keydown', { key: 'Enter', code: 'Enter' })
    await wrapper!.get('footer button:last-child').trigger('click')
    await flushPromises()
    expect(editor.basicDialog.value).toBeNull()
    expect(mocks.create).toHaveBeenCalledWith(expect.objectContaining({
      name: '订单助手', keySlug: 'order-agent', allowedRolesJson: '["采购主管"]',
    }))
    expect(mocks.save).toHaveBeenCalledWith('created-agent', 'c'.repeat(64), expect.objectContaining({ systemPrompt: '仅处理本项目订单' }), expect.objectContaining({ allowedRoles: expect.any(Array) }))
    expect(mocks.push).toHaveBeenCalledWith('/agent/created-agent/edit')
  })

  it('基本信息校验失败时自动定位，不提交草稿', async () => {
    await mountEditor()
    editor.form.name = '   '
    editor.showConfigSection('memory')
    expect(await editor.handleSave()).toBe(false)
    expect(editor.basicDialog.value).toBe('save')
    expect(editor.activeConfigSection.value).toBe('memory')
    expect(mocks.update).not.toHaveBeenCalled()
    expect(mocks.save).not.toHaveBeenCalled()
  })
})

describe('业务能力独立分区', () => {
  it('独立创建不沿用上一个项目，不接入项目业务能力', async () => {
    mocks.routeId = 'new'
    await mountEditor()
    expect(editor.form.projectId).toBeNull()
    expect(editor.form.projectCode).toBeNull()
    expect(editor.canWriteAgent.value).toBe(true)
    expect(editor.businessSummary.value.badge).toBe('关闭')
    const draft = editor.buildConfigDraft()
    expect(draft.toolCatalogMode).toBe('ALLOW_LIST')
    expect(JSON.parse(draft.configJson!).modelSelection).toEqual({ mode: 'FIXED' })
    expect(JSON.parse(draft.configJson! || '{}')).not.toHaveProperty('businessDiscovery')
  })

  it('显式选择项目后无需绑定 Workflow 或 Skill 即可启用三种业务入口', async () => {
    mocks.query = { projectId: '12', projectCode: 'orders' }
    mocks.routeId = 'new'
    await mountEditor()
    expect(editor.businessSummary.value.badge).toBe('3/3')
    const created = editor.buildConfigDraft()
    expect(created.toolCatalogMode).toBe('PROJECT_CAPABILITIES')
    expect(created.tools).toEqual([])
    expect(created.skills).toEqual([])
    expect(JSON.parse(created.configJson!).businessDiscovery).toMatchObject({ interfaces: true, pages: true, actions: true })
  })

  it('编辑页可直接打开业务能力，切换分区和主开关保留草稿与绑定', async () => {
    mocks.query = { tab: 'config', section: 'business' }
    const configJson = JSON.stringify({ businessDiscovery: { pages: true, actions: false, limit: 4 } })
    const skills = [{ skillId: 12, skillVersionId: 34 }]
    const tools = [{ workflowId: 'orders', toolName: 'lookup_orders', riskLevel: 'READ', permissionKey: 'orders' }]
    mocks.context.mockResolvedValueOnce({ data: { revision: 'a'.repeat(64), base: { ...draft, configJson, tools, skills } } })
    await mountEditor()
    expect(editor.activeSection.value).toBe('config')
    expect(editor.activeConfigSection.value).toBe('business')
    expect(editor.businessSummary.value.badge).toBe('关闭')
    const before = editor.buildConfigDraft()
    editor.useProjectCapabilities.value = true
    editor.showConfigSection('workflows')
    editor.showConfigSection('skills')
    editor.showConfigSection('business')
    expect(editor.businessSummary.value.badge).toBe('2/3')
    expect(editor.businessSummary.value.text).toContain('业务接口、页面导航')
    const updated = editor.buildConfigDraft()
    expect(updated.tools).toEqual(before.tools)
    expect(updated.skills).toEqual(before.skills)
    expect(updated.configJson).toBe(before.configJson)
    expect(updated.toolCatalogMode).toBe('PROJECT_CAPABILITIES')
  })
})

describe('human and AI Agent draft collaboration', () => {
  it('requires an explicit executor before saving a newly enabled delegation strategy', async () => {
    await mountEditor()
    editor.entryConfigText.value = JSON.stringify({
      managedExecutor: { enabled: true, autoRouteEnabled: true, executorProvider: '' },
    })
    expect(() => editor.buildConfigDraft()).toThrow('选择托管执行器')
    editor.entryConfigText.value = '{}'
    expect(() => editor.buildConfigDraft()).not.toThrow()
  })
  it('keeps reviewed script policy only for the existing Skill version', async () => {
    const skills = [{ skillId: 12, skillVersionId: 34, scriptPolicy: 'SANDBOX_REVIEWED', hasScripts: true }]
    mocks.context.mockResolvedValueOnce({ data: { revision: 'a'.repeat(64), base: { ...draft, skills } } })
    await mountEditor()
    expect(editor.skillBindings.value[0].scriptPolicy).toBe('SANDBOX_REVIEWED')
    expect(editor.buildConfigDraft().skills?.[0].scriptPolicy).toBe('SANDBOX_REVIEWED')
    editor.skillReplaceTargetIndex.value = 0
    editor.chooseSkillRow({
      skill: { id: 12, publisher: 'demo', name: 'example' },
      version: { id: 35, hasScripts: true },
    } as Parameters<typeof editor.chooseSkillRow>[0])
    expect(editor.buildConfigDraft().skills?.[0]).toMatchObject({ skillVersionId: 35, scriptPolicy: 'DENY' })
  })

  it('publishes the registered SDK draft without saving an editable copy', async () => {
    mocks.getAgent.mockResolvedValueOnce({ data: { id: 'agent-1', projectCode: 'orders',
      definitionAuthority: 'SDK', sourceCode: 'after-sales', sourceRevision: 2 } })
    mocks.publish.mockResolvedValueOnce({ data: { base: { ...draft, status: 'ACTIVE' } } })
    vi.spyOn(ElMessageBox, 'confirm').mockResolvedValue('confirm' as never)
    await mountEditor()
    expect(editor.canWriteAgent.value).toBe(false)
    await editor.handlePublish()
    expect(mocks.publish).toHaveBeenCalledWith('agent-1', draft.id, 'a'.repeat(64), { orders: 42 }, undefined)
    expect(mocks.update).not.toHaveBeenCalled()
    expect(mocks.save).not.toHaveBeenCalled()
  })
  it('uses the published write floor when adding a Workflow', async () => {
    mocks.workflowVersions.mockResolvedValue({ data: [{ status: 'ACTIVE', snapshotJson: JSON.stringify({ businessMethodRiskFloor: 'WRITE' }) }] })
    await mountEditor()
    editor.publishedWorkflows.value = [{ id: 'shop', keySlug: 'shop', name: '取消订单' }]
    editor.workflowPickerVisible.value = true
    editor.workflowPickerSelection.value = ['shop']
    await editor.applyWorkflowPickerSelection()
    expect(editor.workflowTools.value[0]).toMatchObject({ riskLevel: 'WRITE', readOnly: false })
    expect(JSON.parse(editor.buildConfigDraft().configJson!).workflowPolicies).toEqual({ shop: defaultWorkflowPolicy() })
  })

  it('keeps the picker open on version lookup failure and ignores results after cancellation', async () => {
    const error = vi.spyOn(ElMessage, 'error').mockImplementation(() => undefined as never)
    mocks.workflowVersions.mockRejectedValueOnce(new Error('offline'))
    await mountEditor()
    editor.publishedWorkflows.value = [{ id: 'shop', keySlug: 'shop', name: '商城' }]
    editor.workflowPickerVisible.value = true
    editor.workflowPickerSelection.value = ['shop']
    await editor.applyWorkflowPickerSelection()
    expect(editor.workflowTools.value).toEqual([])
    expect(editor.workflowPickerVisible.value).toBe(true)
    expect(error).toHaveBeenCalled()
    let finish!: (value: unknown) => void
    mocks.workflowVersions.mockImplementationOnce(() => new Promise(resolve => { finish = resolve }))
    const pending = editor.applyWorkflowPickerSelection()
    editor.workflowPickerVisible.value = false
    finish({ data: [{ status: 'ACTIVE', snapshotJson: JSON.stringify({ businessMethodRiskFloor: 'WRITE' }) }] })
    await pending
    expect(editor.workflowTools.value).toEqual([])
  })

  it('requires an explicit operation type when a published version has no reliable risk', async () => {
    vi.spyOn(ElMessage, 'error').mockImplementation(() => undefined as never)
    mocks.workflowVersions.mockResolvedValue({ data: [{ status: 'ACTIVE', snapshotJson: '{}' }] })
    await mountEditor()
    editor.publishedWorkflows.value = [{ id: 'shop', keySlug: 'shop', name: '商城' }]
    editor.workflowPickerVisible.value = true
    editor.workflowPickerSelection.value = ['shop']
    await editor.applyWorkflowPickerSelection()
    expect(editor.workflowTools.value[0].riskLevel).toBeUndefined()
    expect(await editor.saveDraft()).toBe(false)
    expect(mocks.save).not.toHaveBeenCalled()
    expect(mocks.update).not.toHaveBeenCalled()
  })

  it('does not apply a version response after the selection changes', async () => {
    let finish!: (value: unknown) => void
    mocks.workflowVersions.mockImplementationOnce(() => new Promise(resolve => { finish = resolve }))
    await mountEditor()
    editor.publishedWorkflows.value = [{ id: 'shop', keySlug: 'shop', name: '商城' }]
    editor.workflowPickerVisible.value = true
    editor.workflowPickerSelection.value = ['shop']
    const pending = editor.applyWorkflowPickerSelection()
    editor.workflowPickerSelection.value = []
    finish({ data: [{ status: 'ACTIVE', snapshotJson: JSON.stringify({ businessMethodRiskFloor: 'WRITE' }) }] })
    await pending
    expect(editor.workflowTools.value).toEqual([])
    expect(editor.workflowPickerVisible.value).toBe(true)
  })

  it('keeps unsaved human input and reports a conflict when the shared draft changed', async () => {
    const error = vi.spyOn(ElMessage, 'error').mockImplementation(() => undefined as never)
    mocks.save.mockRejectedValue({ response: { status: 409, data: { code: 'AGENT_DRAFT_CHANGED' } } })
    await mountEditor()
    editor.supervisor.systemPrompt = '人工未保存的修改'
    expect(await editor.saveDraft()).toBe(false)
    expect(mocks.save).toHaveBeenCalledWith('agent-1', 'a'.repeat(64), expect.objectContaining({ systemPrompt: '人工未保存的修改' }), expect.objectContaining({ name: '订单助手' }))
    expect(editor.supervisor.systemPrompt).toBe('人工未保存的修改')
    expect(error).toHaveBeenCalledWith(expect.objectContaining({
      message: expect.stringContaining('请先复制需要保留的内容'), duration: 0, showClose: true,
    }))
  })

  it('uses the returned revision on the next save', async () => {
    mocks.save.mockResolvedValue({ data: { revision: 'b'.repeat(64), base: { ...draft, systemPrompt: '人工修改' } } })
    await mountEditor()
    editor.supervisor.systemPrompt = '人工修改'
    expect(await editor.saveDraft()).toBe(true)
    expect(await editor.saveDraft()).toBe(true)
    expect(mocks.save.mock.calls.map(call => call[1])).toEqual(['a'.repeat(64), 'b'.repeat(64)])
  })

  it('独立团队首次保存先取得应用身份，不提交个人模型或无权限的绑定空数组', async () => {
    mocks.routeId = 'new'
    mocks.context.mockResolvedValueOnce({ data: { agentId: 'created-agent', projectId: null, projectCode: null,
      revision: 'c'.repeat(64), base: null } })
    mocks.save.mockResolvedValueOnce({ data: { revision: 'd'.repeat(64), base: draft } })
    await mountEditor()
    editor.form.name = '团队助手'
    editor.form.keySlug = 'team-agent'
    await editor.loadModelInstances()
    expect(getModelInstances).not.toHaveBeenCalled()
    editor.supervisor.modelInstanceId = 'personal-only'
    expect(await editor.saveDraft()).toBe(true)
    const [, , changes, identity] = mocks.save.mock.calls[0]
    expect(changes).toMatchObject({ toolCatalogMode: 'ALLOW_LIST', modelInstanceId: '' })
    expect(changes).not.toHaveProperty('skills')
    expect(changes).not.toHaveProperty('remoteAgents')
    expect(identity).toMatchObject({ projectCode: null, projectId: null, allowedRoles: [] })
    expect(mocks.push).toHaveBeenCalledWith('/agent/created-agent/edit')
  })

  it('独立 Agent 逐系统挂载，同名模块的排除与员工权限互不串用，保存只发送范围', async () => {
    mocks.getAgent.mockResolvedValueOnce({ data: { id: 'agent-1', name: '团队助手', keySlug: 'team-agent',
      projectCode: null, projectId: null, resourceActions: ['READ', 'WRITE'] } })
    mocks.context.mockResolvedValueOnce({ data: { agentId: 'agent-1', projectCode: null, projectId: null,
      revision: 'c'.repeat(64), base: { ...draft, configJson: '{"customValue":12}' } } })
    mocks.marketOptions.mockResolvedValue({ data: [] })
    const targets = [{ projectId: 11, projectCode: 'erp', name: '订单' }, { projectId: 12, projectCode: 'wms', name: '库存' }]
    mocks.systems.mockResolvedValueOnce({ data: targets })
    const item = { name: 'query', title: '查询', type: 'CAPABILITY', key: 'CAPABILITY:query',
      groups: { 'project-module:orders': '订单模块' }, readOnly: true, approval: false, bytes: 31 }
    const catalog = { opened: true, modulesComplete: true, maxBytes: 16000, canPreview: true, items: [item] }
    mocks.catalog.mockResolvedValue({ data: catalog })
    await mountEditor('business')
    editor.showConfigSection('business')
    await flushPromises()
    expect(mocks.systems).toHaveBeenCalledWith({ kind: 'AGENT', id: 'agent-1' }, expect.anything())
    const panel = wrapper!.getComponent({ name: 'AgentBusinessSystems' })
    const press = async (label: string) => {
      await panel.findAll('button').find(node => node.text().includes(label))!.trigger('click')
      await flushPromises()
    }
    const addSystem = async (id: number) => {
      panel.getComponent({ name: 'ElSelect' }).vm.$emit('update:modelValue', id)
      await flushPromises()
      await press('关联项目')
    }
    await addSystem(11)
    await press('订单模块')
    panel.findAllComponents({ name: 'ElSelect' }).find(node => node.classes().includes('rule'))!.vm.$emit('change', 'READ')
    await flushPromises()
    expect(panel.text()).toContain('随模块')
    await panel.get('.record .name input[type="checkbox"]').setValue(false)
    expect(panel.text()).toContain('已排除')
    await addSystem(12)
    expect(panel.text()).not.toContain('已排除')
    await panel.get('.record .name input[type="checkbox"]').setValue(true)
    await panel.get('input[aria-label="平台人员 ID"]').setValue('91')
    await press('预览员工权限')
    expect(mocks.catalog.mock.calls[mocks.catalog.mock.calls.length - 1][0]).toEqual({ kind: 'AGENT', id: 'agent-1', projectCode: 'wms', projectId: 12, platformUserId: 91 })
    expect(panel.text()).toContain('wms · 人员 #91')
    await press('erp · #11')
    expect(panel.text()).toContain('已排除')
    expect(panel.text()).not.toContain('人员 #91')
    const saved = editor.buildConfigDraft()
    expect(saved.toolCatalogMode).toBe('PROJECT_CAPABILITIES')
    const config = JSON.parse(saved.configJson!)
    expect(config.customValue).toBe(12)
    expect(config.businessDiscovery).toMatchObject({ sourceVersion: 2, ownerEnabled: false, pages: false, actions: false, interfaces: true })
    expect(config.businessDiscovery.systems).toEqual([
      { projectId: 11, projectCode: 'erp', scope: { projectCode: 'erp', mode: 'CUSTOM', follow: 'READ',
        modules: { 'project-module:orders': 'READ' }, include: [], exclude: ['CAPABILITY:query'] } },
      { projectId: 12, projectCode: 'wms', scope: { projectCode: 'wms', mode: 'CUSTOM', follow: 'READ',
        modules: {}, include: ['CAPABILITY:query'], exclude: [] } },
    ])
    await press('移除项目')
    await press('确认移除 erp')
    expect(JSON.parse(editor.buildConfigDraft().configJson!).businessDiscovery.systems).toHaveLength(1)
    await press('移除项目')
    await press('确认移除 wms')
    expect(editor.buildConfigDraft().toolCatalogMode).toBe('ALLOW_LIST')
    expect(JSON.parse(editor.buildConfigDraft().configJson!)).not.toHaveProperty('businessDiscovery')
  })

  it('新草稿移除发布版的系统 pins，拒绝来源错配并保留市场连接', async () => {
    mocks.getAgent.mockResolvedValueOnce({ data: { id: 'agent-1', name: '团队助手', keySlug: 'team-agent',
      projectCode: null, projectId: null, resourceActions: ['READ', 'WRITE'] } })
    mocks.context.mockResolvedValueOnce({ data: { agentId: 'agent-1', projectCode: null, projectId: null,
      revision: 'c'.repeat(64), base: draft } })
    await mountEditor()
    const row = { projectCode: 'erp', projectId: 11, scope: { mode: 'CUSTOM', follow: 'READ', projectCode: 'erp',
      include: ['CAPABILITY:query'], pins: { 'CAPABILITY:query': ['c'.repeat(64)] } } }
    const businessDiscovery = { sourceVersion: 2, ownerEnabled: false, systems: [row] }
    editor.entryConfigText.value = JSON.stringify({ businessDiscovery })
    expect(JSON.parse(editor.buildConfigDraft().configJson!).businessDiscovery.systems[0].scope).not.toHaveProperty('pins')
    editor.entryConfigText.value = JSON.stringify({ businessDiscovery: { ...businessDiscovery, systems: [row, row] } })
    expect(() => editor.buildConfigDraft()).toThrow('重复')
    editor.entryConfigText.value = JSON.stringify({ businessDiscovery: { ...businessDiscovery, systems: [{ ...row, projectCode: 'wms' }] } })
    expect(() => editor.buildConfigDraft()).toThrow('范围无效')
    editor.entryConfigText.value = JSON.stringify({ businessDiscovery, marketTools: [
      { connectionId: 12, operationId: 30, connectionRevision: 2, sourceRevision: 'c'.repeat(64) },
    ] })
    expect(JSON.parse(editor.buildConfigDraft().configJson!)).toMatchObject({
      businessDiscovery: { sourceVersion: 2, ownerEnabled: false }, marketTools: [{ connectionId: 12 }],
    })
  })

  it('将市场连接固定在当前独立 Agent 草稿，保留其他扩展且不带可执行地址', async () => {
    mocks.getAgent.mockResolvedValueOnce({ data: { id: 'agent-1', name: '团队助手', keySlug: 'team-agent',
      projectCode: null, projectId: null, resourceActions: ['READ', 'WRITE'] } })
    const base = { ...draft, configJson: '{"customValue":12}' }
    mocks.context.mockResolvedValueOnce({ data: { agentId: 'agent-1', projectCode: null, projectId: null,
      revision: 'c'.repeat(64), base } })
    mocks.save.mockResolvedValueOnce({ data: { revision: 'd'.repeat(64), base } })
    const pin = { connectionId: 12, operationId: 30, connectionRevision: 2, sourceRevision: 'c'.repeat(64) }
    mocks.marketOptions.mockResolvedValueOnce({ data: [{ ...pin, origin: 'https://weather.invalid', name: '天气' }] })
    await mountEditor('business')
    expect(wrapper!.findComponent({ name: 'MarketBindingPicker' }).exists()).toBe(false)
    editor.showConfigSection('market')
    await flushPromises()
    expect(mocks.marketOptions).toHaveBeenCalledWith({ appKind: 'AGENT', appId: 'agent-1' })
    wrapper!.getComponent({ name: 'MarketBindingPicker' }).getComponent({ name: 'ElSelect' }).vm.$emit('update:modelValue', 12)
    await flushPromises()
    await wrapper!.findAll('button').find(b => b.text() === '加入当前草稿')!.trigger('click')
    expect(await editor.saveDraft()).toBe(true)
    const [id, revision, body] = mocks.save.mock.calls[0]
    expect(id).toBe('agent-1')
    expect(revision).toBe('c'.repeat(64))
    expect(JSON.parse(body.configJson)).toMatchObject({ customValue: 12, marketTools: [pin] })
    expect(body.configJson).not.toContain('weather.invalid')
  })

  it('重新打开独立知识绑定只认固定版本返回的资源 ID，保存不回写只读标识', async () => {
    mocks.getAgent.mockResolvedValueOnce({ data: { id: 'agent-1', name: '独立助手', keySlug: 'team-agent',
      projectCode: null, projectId: null, resourceActions: ['READ', 'WRITE', 'MANAGE'] } })
    const tool = { workflowId: 'wf-14', workflowKeySlug: 'kb-qa-unique', workflowVersionId: 8,
      knowledgeBaseId: 14, toolName: 'knowledge', enabled: true, riskLevel: 'READ', readOnly: true }
    mocks.context.mockResolvedValueOnce({ data: { agentId: 'agent-1', projectCode: null, projectId: null,
      revision: 'c'.repeat(64), base: { ...draft, tools: [tool] } } })
    await mountEditor()
    const kb = { id: 14, code: 'same' } as Parameters<typeof editor.addKnowledgeBase>[0]
    expect(editor.knowledgeOptionAttached(kb)).toBe(true)
    expect(editor.knowledgeOptionAttached({ ...kb, id: 17 })).toBe(false)
    const saved = editor.buildConfigDraft().tools[0]
    expect(saved.workflowId).toBe('wf-14')
    expect(saved).not.toHaveProperty('knowledgeBaseId')
    Object.assign(editor.workflowTools.value[0], { knowledgeBaseId: 14 })
    mocks.save.mockResolvedValueOnce({ data: { revision: 'd'.repeat(64), base: { ...draft, tools: [tool] } } })
    expect(await editor.saveDraft()).toBe(true)
    const submitted = mocks.save.mock.calls[0][2].tools[0]
    expect(submitted).toMatchObject({ workflowId: 'wf-14', workflowVersionId: 8, priority: 0 })
    expect(submitted).not.toHaveProperty('knowledgeBaseId')
    editor.workflowTools.value[0].workflowId = 'wf-other'
    expect(editor.knowledgeOptionAttached(kb)).toBe(false)
  })

  it('独立知识库即使同名也按资源 ID 显示已添加状态，移除后可再选', async () => {
    mocks.getAgent.mockResolvedValueOnce({ data: { id: 'agent-1', name: '独立助手', keySlug: 'team-agent',
      projectCode: null, projectId: null, resourceActions: ['READ', 'WRITE', 'MANAGE'] } })
    mocks.context.mockResolvedValueOnce({ data: { agentId: 'agent-1', projectCode: null, projectId: null,
      revision: 'c'.repeat(64), base: draft } })
    await mountEditor()
    const kb = { id: 14, name: '制度', code: 'policy', scope: 'RESOURCE', resourceActions: ['MANAGE'] } as Parameters<typeof editor.addKnowledgeBase>[0]
    const other = { ...kb, id: 15 }
    expect(editor.knowledgeOptionKey(kb)).not.toBe(editor.knowledgeOptionKey(other))
    mocks.attachKnowledge.mockResolvedValueOnce({ data: {
      workflowId: 'wf-kb', workflowKeySlug: 'kb-qa-resource-id', workflowName: '制度问答',
    } })
    await editor.addKnowledgeBase(kb)
    expect(mocks.attachKnowledge).toHaveBeenCalledWith('agent-1', expect.objectContaining({ knowledgeBaseId: 14 }))
    expect(editor.knowledgeOptionAttached(kb)).toBe(true)
    expect(editor.knowledgeOptionAttached(other)).toBe(false)
    editor.removeWorkflowToolById('wf-kb')
    expect(editor.knowledgeOptionAttached(kb)).toBe(false)
  })

  it('编辑已有独立 Agent 只读应用获准模型，保留无权限修改的 Skill 绑定', async () => {
    mocks.getAgent.mockResolvedValueOnce({ data: { id: 'agent-1', name: '团队助手', keySlug: 'team-agent',
      projectCode: null, projectId: null, resourceActions: ['READ', 'WRITE'] } })
    const base = { ...draft, skills: [{ skillId: 12, skillVersionId: 34 }] }
    mocks.context.mockResolvedValueOnce({ data: { agentId: 'agent-1', projectCode: null, projectId: null,
      revision: 'c'.repeat(64), base } })
    mocks.save.mockResolvedValueOnce({ data: { revision: 'd'.repeat(64), base } })
    await mountEditor()
    expect(getModelInstances).toHaveBeenCalledWith({ forUse: true, appId: 'agent-1', appKind: 'AGENT', modelType: 'LLM' })
    editor.supervisor.systemPrompt = '仅改提示词'
    expect(await editor.saveDraft()).toBe(true)
    expect(mocks.save.mock.calls[0][2]).not.toHaveProperty('skills')
    expect(mocks.save.mock.calls[0][2]).not.toHaveProperty('remoteAgents')
    editor.skillBindings.value = []
    expect(await editor.saveDraft()).toBe(false)
    expect(mocks.save).toHaveBeenCalledTimes(1)
  })

  it('does not create a second Agent if its initial draft save has an uncertain outcome', async () => {
    mocks.routeId = 'new'
    mocks.context.mockResolvedValue({ data: { agentId: 'created-agent', projectId: null, projectCode: null,
      revision: 'c'.repeat(64), base: null } })
    mocks.save.mockRejectedValue(new Error('连接中断'))
    vi.spyOn(ElMessage, 'error').mockImplementation(() => undefined as never)
    await mountEditor()
    editor.form.name = '新助手'
    editor.form.keySlug = 'new-agent'
    expect(await editor.saveDraft()).toBe(false)
    expect(await editor.saveDraft()).toBe(false)
    expect(editor.slugEditable.value).toBe(false)
    expect(mocks.create).toHaveBeenCalledTimes(1)
    expect(mocks.create.mock.calls[0][0]).toMatchObject({ projectId: null, projectCode: null })
    expect(mocks.create.mock.calls[0][0]).not.toHaveProperty('id')
    expect(mocks.save.mock.calls.map(call => call[1])).toEqual(['c'.repeat(64), 'c'.repeat(64)])
  })

  it('does not replace the visible human edits when a version copy conflicts', async () => {
    vi.spyOn(ElMessageBox, 'confirm').mockResolvedValue('confirm' as never)
    const error = vi.spyOn(ElMessage, 'error').mockImplementation(() => undefined as never)
    mocks.copy.mockRejectedValue({ response: { status: 409, data: { code: 'AGENT_DRAFT_CHANGED' } } })
    await mountEditor()
    editor.supervisor.systemPrompt = '尚未保存的内容'
    await editor.handleCopyVersion(draft as never)
    expect(mocks.copy).toHaveBeenCalledWith('agent-1', 4, 'a'.repeat(64))
    expect(editor.supervisor.systemPrompt).toBe('尚未保存的内容')
    expect(error).toHaveBeenCalledWith(expect.objectContaining({
      message: expect.stringContaining('草稿已被其他人或 AI 修改'), duration: 0,
    }))
  })

  it('publishes only the reviewed revision and exact Workflow versions', async () => {
    vi.spyOn(ElMessageBox, 'confirm').mockResolvedValue('confirm' as never)
    const error = vi.spyOn(ElMessage, 'error').mockImplementation(() => undefined as never)
    mocks.save.mockResolvedValue({ data: { revision: 'b'.repeat(64), base: draft } })
    mocks.publish.mockRejectedValue({ response: { status: 409, data: { code: 'AGENT_DRAFT_CHANGED' } } })
    await mountEditor()
    await editor.handlePublish()
    expect(mocks.save).not.toHaveBeenCalled()
    expect(mocks.publish).toHaveBeenCalledWith('agent-1', 4, 'a'.repeat(64), { orders: 42 }, undefined)
    expect(error).toHaveBeenCalledWith(expect.objectContaining({
      message: expect.stringContaining('发布已停止'), duration: 0,
    }))
  })

  it('项目能力必须展示并回传同一份服务端发布摘要', async () => {
    const config = { ...draft, toolCatalogMode: 'PROJECT_CAPABILITIES' }
    mocks.context.mockResolvedValueOnce({ data: { revision: 'a'.repeat(64), base: config } })
    const confirm = vi.spyOn(ElMessageBox, 'confirm').mockResolvedValue('confirm' as never)
    const error = vi.spyOn(ElMessage, 'error').mockImplementation(() => undefined as never)
    await mountEditor()
    await editor.handlePublish()
    expect(error).toHaveBeenCalledWith(expect.stringContaining('业务能力范围尚未核对'))
    expect(confirm).not.toHaveBeenCalled()
    expect(mocks.publish).not.toHaveBeenCalled()
    const businessReview = { digest: 'd'.repeat(64), selected: ['订单列表'], writes: ['关闭订单'], removed: [] }
    mocks.review.mockResolvedValueOnce({ data: { revision: 'a'.repeat(64), workflowVersions: {}, businessReview } })
    mocks.publish.mockResolvedValueOnce({ data: { base: { ...config, status: 'ACTIVE' } } })
    await editor.handlePublish()
    expect(confirm).toHaveBeenCalledTimes(1)
    expect(mocks.publish).toHaveBeenCalledWith('agent-1', draft.id, 'a'.repeat(64), {}, businessReview.digest)
  })

  it('requires an explicit save and keeps the activation switch out of the edit request', async () => {
    await mountEditor()
    editor.form.name = '新名字'
    editor.supervisor.systemPrompt = ''
    editor.supervisor.modelInstanceId = ''
    await editor.handlePublish()
    expect(mocks.review).not.toHaveBeenCalled()
    expect(mocks.publish).not.toHaveBeenCalled()
    mocks.save.mockResolvedValue({ data: { revision: 'b'.repeat(64), base: draft } })
    await editor.saveDraft()
    expect(mocks.update).not.toHaveBeenCalled()
    const [, , changes, identity] = mocks.save.mock.calls[0]
    expect(changes).toMatchObject({ systemPrompt: '', modelInstanceId: '' })
    expect(identity.name).toBe('新名字')
    expect(identity).not.toHaveProperty('enabled')
  })

  it('only updates reviewed pins and refreshes the revision without replacing the saved draft by the active version', async () => {
    vi.spyOn(ElMessageBox, 'confirm').mockResolvedValue('confirm' as never)
    mocks.freshness.mockResolvedValue({ data: { activeConfigVersionId: 9, activeConfigVersionNo: 3, tools: [
      { workflowId: 'orders', stale: true, pinnedWorkflowVersionId: 41, latestWorkflowVersionId: 42 },
      { workflowId: 'other', stale: false, latestWorkflowVersionId: 7 },
    ] } })
    mocks.latest.mockResolvedValue({ data: { published: true, config: { versionNo: 4 } } })
    await mountEditor()
    mocks.context.mockResolvedValue({ data: { revision: 'c'.repeat(64), base: { ...draft, systemPrompt: '保留草稿' },
      active: { ...draft, id: 10, status: 'ACTIVE', systemPrompt: '线上提示词' } } })
    await editor.handlePublishLatestWorkflows()
    expect(mocks.latest).toHaveBeenCalledWith('agent-1', 9, { orders: 42 }, { errorFeedback: 'local' })
    expect(editor.supervisor.systemPrompt).toBe('保留草稿')
    mocks.save.mockResolvedValue({ data: { revision: 'd'.repeat(64), base: draft } })
    editor.supervisor.systemPrompt = '继续编辑'
    await editor.saveDraft()
    expect(mocks.save.mock.calls[0][1]).toBe('c'.repeat(64))
  })

  it('keeps policy separate from guardrails and rejects nested configuration wrappers', async () => {
    await mountEditor()
    editor.policyText.value = JSON.stringify({ allowedTenantIds: ['orders'] })
    editor.middlewareForm.blockedKeywords = ['禁止词']
    const result = JSON.parse(editor.buildConfigDraft().configJson!)
    expect(result.policy.allowedTenantIds).toEqual(['orders'])
    expect(result.middleware.blockedKeywords).toEqual(['禁止词'])
    editor.policyText.value = '{"policy":{}}'
    expect(() => editor.buildConfigDraft()).toThrow('只填写策略内容')
    editor.policyText.value = '{}'
    expect(JSON.parse(editor.buildConfigDraft().configJson!)).not.toHaveProperty('policy')
  })
})
