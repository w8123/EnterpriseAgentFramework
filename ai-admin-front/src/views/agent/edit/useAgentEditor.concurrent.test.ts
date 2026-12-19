import { defineComponent, h, ref } from 'vue'
import { flushPromises, mount } from '@vue/test-utils'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import ElementPlus, { ElMessage, ElMessageBox } from 'element-plus'

const mocks = vi.hoisted(() => ({
  query: {} as Record<string, string>, routeId: 'agent-1', create: vi.fn(), update: vi.fn(), getAgent: vi.fn(), list: vi.fn(),
  context: vi.fn(), save: vi.fn(), copy: vi.fn(), publish: vi.fn(), freshness: vi.fn(), fetchProjects: vi.fn(), push: vi.fn(),
  catalog: vi.fn(), review: vi.fn(), latest: vi.fn(), workflowVersions: vi.fn(),
}))
vi.mock('vue-router', () => ({
  useRoute: () => ({ params: { id: mocks.routeId }, query: mocks.query }),
  useRouter: () => ({ push: mocks.push, replace: mocks.push }),
}))
vi.mock('@/api/agentBusinessCatalog', () => ({ loadBusinessCatalog: mocks.catalog }))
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
  listAgentConfigVersions: mocks.list, getAgentDraftEditContext: mocks.context,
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
vi.mock('@/auth/platformSession', () => ({ platformSessionUser: ref({ userId: 7, username: 'operator',
  permissions: ['agent:read', 'agent:write', 'agent:publish'], permissionGrants: [
    { permissionCode: 'agent:read', scopeType: 'PROJECT', scopeValue: 'orders' },
    { permissionCode: 'agent:write', scopeType: 'PROJECT', scopeValue: 'orders' },
    { permissionCode: 'agent:publish', scopeType: 'PROJECT', scopeValue: 'orders' },
  ] }) }))

import AgentBasicSection from './AgentBasicSection.vue'
import AgentBusinessSection from './AgentBusinessSection.vue'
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

async function mountEditor(withDialog: boolean | 'business' = false) {
  wrapper = mount(defineComponent({
    setup() {
      editor = useAgentEditor()
      provideAgentEditor(editor)
      return () => withDialog === 'business' ? h(AgentBusinessSection) : withDialog ? h(AgentBasicSection) : h('div')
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
  mocks.query = {}
  mocks.routeId = 'agent-1'
  mocks.fetchProjects.mockResolvedValue([{ id: 12, projectCode: 'orders' }])
  mocks.getAgent.mockResolvedValue({ data: { id: 'agent-1', name: '订单助手', keySlug: 'orders-agent',
    projectId: 12, projectCode: 'orders', visibility: 'PROJECT', enabled: true } })
  mocks.review.mockResolvedValue({ data: { revision: 'a'.repeat(64), workflowVersions: { orders: 42 } } })
  mocks.list.mockResolvedValue({ data: [draft] })
  mocks.context.mockResolvedValue({ data: { agentId: 'agent-1', projectId: 12, projectCode: 'orders',
    revision: 'a'.repeat(64), base: draft } })
  mocks.freshness.mockResolvedValue({ data: { tools: [] } })
  mocks.update.mockResolvedValue({ data: {} })
  mocks.create.mockResolvedValue({ data: { id: 'created-agent' } })
  mocks.push.mockResolvedValue(undefined)
})

afterEach(() => { wrapper?.unmount(); wrapper = undefined; vi.restoreAllMocks() })

describe('Agent 编辑工作区', () => {
  it('能力管理按需读取目录，排除、停用和跨项目切换后原项目规则仍可恢复', async () => {
    const scope = { mode: 'CUSTOM', projectCode: 'orders', modules: { 'module:orders': 'ALL' } }
    mocks.context.mockResolvedValueOnce({ data: { revision: 'b'.repeat(64), base: {
      ...draft, toolCatalogMode: 'PROJECT_CAPABILITIES', configJson: JSON.stringify({ businessDiscovery: { scope } }),
    } } })
    mocks.fetchProjects.mockResolvedValueOnce([{ id: 12, projectCode: 'orders' }, { id: 13, projectCode: 'another' }])
    const item = { name: 'find', title: '查询订单', type: 'CAPABILITY', key: 'CAPABILITY:orders:find',
      groups: { 'module:orders': '订单' }, readOnly: true, approval: false }
    mocks.catalog.mockResolvedValue({ data: { opened: true, modulesComplete: true, items: [item] } })
    await mountEditor('business')
    expect(mocks.catalog).not.toHaveBeenCalled()
    editor.showConfigSection('business')
    await flushPromises()
    expect(mocks.catalog).toHaveBeenCalledTimes(1)
    expect(mocks.catalog.mock.calls[0][0].agentId).toBe('orders-agent')
    expect(wrapper!.text()).toContain('随模块')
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
  it('新建时无需绑定 Workflow 或 Skill 即可启用三种业务入口', async () => {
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
    expect(mocks.publish).toHaveBeenCalledWith('agent-1', draft.id, 'a'.repeat(64), { orders: 42 })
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

  it('does not create a second Agent if its initial draft save has an uncertain outcome', async () => {
    mocks.routeId = 'new'
    mocks.context.mockResolvedValue({ data: { agentId: 'created-agent', projectId: 12, projectCode: 'orders',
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
    expect(mocks.publish).toHaveBeenCalledWith('agent-1', 4, 'a'.repeat(64), { orders: 42 })
    expect(error).toHaveBeenCalledWith(expect.objectContaining({
      message: expect.stringContaining('发布已停止'), duration: 0,
    }))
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
