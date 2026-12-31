import { beforeEach, afterEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount, type VueWrapper } from '@vue/test-utils'
import { nextTick, ref, type Ref } from 'vue'
import ElementPlus from 'element-plus'
import { createPinia } from 'pinia'
import ResourceImpactPanel from '@/views/settings/personnel/ResourceImpactPanel.vue'
import ResourceAccessDialog from '@/components/common/ResourceAccessDialog.vue'
import PersonalApps from '@/views/me/PersonalApps.vue'
import { canCreateIndependent, canDiscoverMarket, granted, independent, matchesApplicationFilter } from './independentResources'
import { platformSessionId } from './platformSession'

const http = vi.hoisted(() => ({ get: vi.fn(), put: vi.fn(), post: vi.fn() }))
vi.mock('@/api/request', () => ({ controlRequest: http }))
vi.mock('@/auth/platformSession', () => ({ platformSessionId: ref('session-one'), platformSessionUser: ref({ userId: 90 }) }))

const session = platformSessionId as Ref<string>
const wrappers: VueWrapper[] = []
const global = {
  plugins: [ElementPlus],
  stubs: {
    AppDialog: { template: '<dialog open><slot/><footer><slot name="footer"/></footer></dialog>' },
    LiquidGlassButton: { template: '<button><slot /></button>' },
    LiquidGlassInput: true,
    LiquidGlassSelect: {
      name: 'LiquidGlassSelect',
      props: ['modelValue'],
      emits: ['update:modelValue'],
      template: '<select :value="modelValue" @change="$emit(\'update:modelValue\', $event.target.value)"><slot /></select>',
    },
    ElOption: { props: ['label', 'value'], template: '<option :value="value">{{ label }}</option>' },
    ElDatePicker: true,
  },
}
const current = () => wrappers[wrappers.length - 1]
async function click(label: string) {
  const button = current().findAll('button').find(button => button.text() === label)
  if (!button) throw new Error('找不到按钮 ' + label)
  await button.trigger('click')
  await flushPromises()
}
const policy = {
  kind: 'MODEL', id: 'chat-42', ownerUserId: 80, ownerName: '负责人', revision: 14,
  availableActions: ['READ', 'WRITE', 'USE', 'MANAGE'], grants: [],
}
const app = { subjectType: 'AGENT', subjectId: 'a-53', subjectName: '智能体' }
const owner = { subjectType: 'USER', subjectId: 80, subjectName: '负责人' }
const team = { subjectType: 'TEAM', subjectId: 4, subjectName: '业务团队' }
const base = '/api/platform/resource-access/MODEL/chat-42'
async function openPolicy() {
  http.get.mockResolvedValueOnce({ data: policy }).mockResolvedValueOnce({ data: [owner, team, app] })
  wrappers.push(mount(ResourceAccessDialog, { props: { resourceId: policy.id, kind: 'MODEL' }, global }))
  await flushPromises()
}
async function addCandidate(value: string) {
  await current().get('select').setValue(value)
  await click('添加')
}
beforeEach(() => {
  vi.resetAllMocks()
  session.value = 'session-one'
})
afterEach(() => wrappers.splice(0).forEach(wrapper => wrapper.unmount()))

describe('独立资源的权限边界', () => {
  it('项目和工作区写权限不会授予独立创建权限', () => {
    const write = 'agent:write'
    const allowed = (scopeType: string, scopeValue: string, permissionCode = write) =>
      canCreateIndependent({ userId: 1, username: 'writer', permissions: [write],
        permissionGrants: [{ scopeType, scopeValue, permissionCode }] }, write)
    expect(allowed('PROJECT', 'erp')).toBe(false)
    expect(allowed('WORKSPACE', 'BUILD')).toBe(false)
    expect(allowed('INDEPENDENT', 'erp')).toBe(false)
    expect(allowed('INDEPENDENT', '*', 'workflow:write')).toBe(false)
    expect(allowed('INDEPENDENT', '*')).toBe(true)
    expect(allowed('GLOBAL', '*', '*')).toBe(true)
    expect(allowed('INDEPENDENT', '*', '*')).toBe(false)
  })

  it('独立开发人员可以发现市场，项目读写不能扩大为独立应用权限', () => {
    const permitted = (scopeType: string, permissionCode: string) => canDiscoverMarket({
      userId: 1, username: 'developer', permissions: [permissionCode],
      permissionGrants: [{ scopeType, scopeValue: '*', permissionCode }],
    })
    expect(permitted('INDEPENDENT', 'agent:read')).toBe(true)
    expect(permitted('INDEPENDENT', 'workflow:write')).toBe(true)
    expect(permitted('PROJECT', 'agent:write')).toBe(false)
    expect(permitted('INDEPENDENT', 'model:manage')).toBe(false)
    expect(permitted('GLOBAL', 'platform:read')).toBe(true)
    expect(canDiscoverMarket(null)).toBe(false)
  })

  it('只有项目 ID 或编码的记录也不能用独立授权绕过项目权限', () => {
    expect(independent({ projectId: 8 })).toBe(false)
    expect(granted({ projectCode: 'sales', resourceActions: ['WRITE'] }, 'WRITE')).toBe(false)
    expect(granted({}, 'WRITE')).toBe(false)
    expect(granted({ resourceActions: ['USE'] }, 'READ')).toBe(false)
    expect(matchesApplicationFilter({ resourceActions: ['USE'] }, 'COLLABORATION')).toBe(false)
    expect(matchesApplicationFilter({ resourceActions: ['READ'] }, 'COLLABORATION')).toBe(true)
    expect(matchesApplicationFilter({ resourceActions: ['READ', 'MANAGE'] }, 'COLLABORATION')).toBe(false)
    expect(matchesApplicationFilter({ resourceActions: ['MANAGE'] }, 'MANAGE')).toBe(true)
  })

  it('应用仅能获得使用权，不能重复添加或向负责人授权，预览后才写入服务器', async () => {
    await openPolicy()
    expect(current().find('.inspection').exists()).toBe(false)
    expect(current().get('select').text()).not.toContain('负责人')
    await addCandidate('AGENT:a-53')
    expect(current().get('select').text()).not.toContain('智能体')
    expect(current().findAll('article .el-checkbox')).toHaveLength(1)
    expect(current().get('article').text()).toContain('使用')
    const body = { revision: 14, grants: [{ subjectType: 'AGENT', subjectId: 'a-53', actions: ['USE'], expiresAt: null }] }
    const response = { ...policy, grants: [{ ...app, actions: ['USE'] }] }
    http.post.mockResolvedValueOnce({ data: response })
    http.put.mockResolvedValueOnce({ data: { ...response, revision: 15 } })
    await click('预览授权')
    expect(http.post).toHaveBeenCalledWith(base + '/preview', body, expect.any(Object))
    expect(http.put).not.toHaveBeenCalled()
    await click('确认保存')
    expect(http.put).toHaveBeenCalledWith(base, body, expect.any(Object))
    expect(current().emitted('close')).toHaveLength(1)
  })

  it('接任人可以保留原团队调试权限并单独撤销人员使用权，但不能向新成员授予调试权限', async () => {
    const staff = { subjectType: 'USER', subjectId: 99, subjectName: '原协作者' }
    const savedTeam = { ...team, actions: ['DEBUG', 'READ'], expiresAt: '2099-12-01T00:00:00Z' }
    const saved = { ...policy, kind: 'AGENT', grants: [{ ...staff, actions: ['USE'] }, savedTeam] }
    http.get.mockResolvedValueOnce({ data: saved }).mockResolvedValueOnce({ data: [staff, team] })
    wrappers.push(mount(ResourceAccessDialog, { props: { kind: 'AGENT', resourceId: saved.id }, global }))
    await flushPromises()
    const rows = current().findAll('article')
    expect(rows[0].text()).not.toContain('调试')
    expect(rows[1].text()).toContain('调试权限可保留或撤销')
    expect(rows[1].get('el-date-picker-stub').attributes('disabled')).toBeDefined()
    await click('移除')
    const response = { ...saved, grants: [savedTeam] }
    http.post.mockResolvedValueOnce({ data: response })
    http.put.mockResolvedValueOnce({ data: { ...response, revision: saved.revision + 1 } })
    const url = '/api/platform/resource-access/AGENT/' + saved.id
    const body = { revision: saved.revision, grants: [{ subjectType: 'TEAM', subjectId: team.subjectId,
      actions: savedTeam.actions, expiresAt: savedTeam.expiresAt }] }
    await click('预览授权')
    expect(http.post).toHaveBeenCalledWith(url + '/preview', body, expect.any(Object))
    expect(current().text()).toContain('调试、查看')
    await click('确认保存')
    expect(http.put).toHaveBeenCalledWith(url, body, expect.any(Object))
  })

  it('仅能向工作流同时授予知识库使用和外部检索权限', async () => {
    const knowledge = { ...policy, kind: 'KNOWLEDGE', id: '45', availableActions: [...policy.availableActions, 'EXTERNAL_QUERY'] }
    const flow = { subjectType: 'WORKFLOW', subjectId: 'wf-ab', subjectName: '流程' }
    http.get.mockResolvedValueOnce({ data: knowledge }).mockResolvedValueOnce({ data: [flow, app, team] })
    wrappers.push(mount(ResourceAccessDialog, { props: { kind: 'KNOWLEDGE', resourceId: 45 }, global }))
    await flushPromises()
    await addCandidate('WORKFLOW:wf-ab')
    const boxes = current().findAll('article input[type=checkbox]')
    expect(boxes).toHaveLength(2)
    expect(current().get('article').text()).toContain('允许向外部知识源发送检索问题')
    await boxes[1].setValue(true)
    await boxes[0].setValue(false)
    expect(current().get('[role=alert]').text()).toContain('同时勾选使用')
    await click('预览授权')
    expect(http.post).not.toHaveBeenCalled()
    await boxes[0].setValue(true)
    await addCandidate('AGENT:a-53')
    await addCandidate('TEAM:4')
    const rows = current().findAll('article')
    expect(rows[1].findAll('.el-checkbox')).toHaveLength(1)
    expect(rows[2].text()).not.toContain('外部知识源')
    await rows[2].get('input[type=checkbox]').setValue(true)
    http.post.mockResolvedValueOnce({ data: knowledge })
    await click('预览授权')
    expect(http.post).toHaveBeenCalledWith('/api/platform/resource-access/KNOWLEDGE/45/preview', expect.objectContaining({
      grants: expect.arrayContaining([expect.objectContaining({ subjectType: 'WORKFLOW', subjectId: 'wf-ab',
        actions: expect.arrayContaining(['USE', 'EXTERNAL_QUERY']) })]),
    }), expect.any(Object))
  })

  it('写权限缺少查看时拒绝预览，冲突后必须重读，管理权不可转授', async () => {
    await openPolicy()
    await addCandidate('TEAM:4')
    const boxes = current().findAll('article input[type=checkbox]')
    expect(boxes).toHaveLength(3)
    await boxes[1].setValue(true)
    expect(current().get('[role=alert]').text()).toContain('同时勾选查看')
    await click('预览授权')
    expect(http.post).not.toHaveBeenCalled()
    await boxes[0].setValue(true)
    http.post.mockRejectedValueOnce({ response: { status: 409, data: { message: '授权已变化' } } })
    await click('预览授权')
    expect(current().get('[role=alert]').text()).toContain('重新读取')
    await click('预览授权')
    expect(http.post).toHaveBeenCalledTimes(1)
    expect(http.put).not.toHaveBeenCalled()
  })

  it('无法读取授权时不允许提交空清单', async () => {
    http.get.mockRejectedValueOnce({ response: { status: 403 } })
    await openPolicy()
    expect(current().text()).toContain('无法读取授权')
    await click('预览授权')
    expect(http.post).not.toHaveBeenCalled()
    expect(http.put).not.toHaveBeenCalled()
  })
})

describe('检查个人工作台使用权限', () => {
  const employee = { subjectType: 'USER', subjectName: '小林', subjectId: 17 }
  const result = {
    allowed: true, sources: ['业务团队授权'], truncated: true,
    dependencies: [
      { appKind: 'AGENT', appId: 'a-53', kind: 'WORKFLOW', id: 'flow-7', depth: 1, externalQuery: false },
      { appKind: 'WORKFLOW', appId: 'flow-7', kind: 'KNOWLEDGE', id: '18', depth: 2,
        expiresAt: '2031-10-01T00:00:00Z', externalQuery: true },
    ],
  }
  async function openApp(kind: 'AGENT' | 'WORKFLOW' = 'AGENT') {
    const resourceId = kind === 'AGENT' ? 'a-53' : 'wf-1'
    const saved = { ...policy, kind, id: resourceId, grants: [{ ...employee, actions: ['USE'] }] }
    http.get.mockResolvedValueOnce({ data: saved }).mockResolvedValueOnce({ data: [owner, employee, team, app] })
    wrappers.push(mount(ResourceAccessDialog, { props: { resourceId, kind }, global }))
    await flushPromises()
    await current().get('.inspection summary').trigger('click')
    return current().get('select[aria-label="待检查员工"]')
  }

  it('人员单选可检查负责人和已授权员工，仅读取保存的授权，并区分直接和间接依赖', async () => {
    const select = await openApp()
    expect(select.findAll('option').map(row => row.text())).toEqual(['负责人 #80', '小林 #17'])
    await click('移除')
    await select.setValue('17')
    expect(http.get).toHaveBeenCalledTimes(2)
    http.get.mockResolvedValueOnce({ data: result })
    await click('检查')
    expect(http.get).toHaveBeenLastCalledWith('/api/platform/resource-access/AGENT/a-53/inspection',
      { errorFeedback: 'local', params: { userId: 17 } })
    const panel = current().get('.inspection')
    expect(panel.text()).toContain('检查时已保存的授权')
    expect(panel.text()).toContain('个人工作台使用当前发布版本')
    expect(panel.text()).toContain('版本与运行状态以执行时为准')
    expect(panel.get('[role=status]').text()).toContain('小林 #17 · 满足使用权限')
    expect(panel.text()).toContain('业务团队授权')
    expect(panel.text()).toContain('未核对版本实际绑定')
    expect(panel.text()).toContain('不能据此判断能否运行成功')
    const grants = panel.findAll('li')
    expect(grants[0].text()).toContain('直接授权')
    expect(grants[0].text()).toContain('工作流 #flow-7')
    expect(grants[0].text()).toContain('长期有效')
    expect(grants[1].text()).toContain('间接授权 · 第 2 层')
    expect(grants[1].text()).toContain('知识库 #18')
    expect(grants[1].text()).toContain('到期')
    expect(grants[1].text()).toContain('允许向外部知识源发送检索问题')
    expect(panel.get('[role=alert]').text()).toContain('无权继续查看')
    expect(http.post).not.toHaveBeenCalled()
    expect(http.put).not.toHaveBeenCalled()
    await select.setValue('80')
    expect(panel.text()).not.toContain('业务团队授权')
    expect(panel.findAll('li')).toHaveLength(0)
  })

  it('切换员工忽略迟到的允许结果，拒绝原因与请求失败分别显示', async () => {
    const select = await openApp('WORKFLOW')
    await select.setValue('80')
    let finish!: (value: unknown) => void
    http.get.mockReturnValueOnce(new Promise(resolve => { finish = resolve }))
    await click('检查')
    await select.setValue('17')
    http.get.mockResolvedValueOnce({ data: { allowed: false, sources: ['未授予使用权'], dependencies: [], truncated: false } })
    await click('检查')
    expect(http.get).toHaveBeenLastCalledWith('/api/platform/resource-access/WORKFLOW/wf-1/inspection',
      expect.objectContaining({ params: { userId: 17 } }))
    finish({ data: result })
    await flushPromises()
    const panel = current().get('.inspection')
    expect(panel.text()).toContain('小林 #17 · 不满足使用权限')
    expect(panel.text()).toContain('未授予使用权')
    expect(panel.text()).not.toContain('业务团队授权')
    http.get.mockResolvedValueOnce({ data: { allowed: false, sources: [], dependencies: [], truncated: false } })
    await click('检查')
    expect(panel.text()).toContain('未找到生效的个人或团队使用授权，请同时确认账号状态和有效期。')
    http.get.mockRejectedValueOnce({ response: { status: 403 } })
    await click('检查')
    expect(panel.get('[role=alert]').text()).toContain('无法检查使用权限')
    expect(panel.text()).not.toContain('未授予使用权')
    expect(http.put).not.toHaveBeenCalled()
  })

  it('切换资源时清空检查结果，不复用旧授权', async () => {
    const select = await openApp()
    await select.setValue('17')
    http.get.mockResolvedValueOnce({ data: result })
    await click('检查')
    expect(current().text()).toContain('业务团队授权')
    await current().setProps({ resourceId: 'other' })
    expect(current().text()).not.toContain('业务团队授权')
    expect(current().emitted('close')).toHaveLength(1)
  })
})

describe('个人工作台运行已授权应用', () => {
  const apps = [
    { kind: 'AGENT', id: 'agent-1', name: '查询' },
    { kind: 'WORKFLOW', id: 'wf-1', name: '查询流程' },
  ]
  async function openApps() {
    http.get.mockResolvedValueOnce({ data: apps })
    wrappers.push(mount(PersonalApps, { global: { ...global, plugins: [...global.plugins, createPinia()] } }))
    await flushPromises()
  }
  it('仅展示 output，不携带项目、用户身份或运行配置', async () => {
    await openApps()
    expect(http.get).toHaveBeenCalledWith('/api/me/apps', expect.any(Object))
    await click('提问')
    await current().get('textarea').setValue('  你好  ')
    http.post.mockResolvedValueOnce({ data: { output: '您好', trace: '内部信息' } })
    await click('提交问题')
    expect(http.post).toHaveBeenCalledWith('/api/me/apps/AGENT/agent-1/run', { message: '你好' }, expect.any(Object))
    expect(current().get('pre').text()).toBe('您好')
    expect(current().text()).not.toContain('内部信息')
  })
  it('工作流只接受 JSON 对象，使用权撤销后清空当前应用，禁止自动重试', async () => {
    await openApps()
    await click('运行工作流')
    await current().get('textarea').setValue('[]')
    await click('运行')
    expect(http.post).not.toHaveBeenCalled()
    await current().get('textarea').setValue('{"question":"申请流程"}')
    http.post.mockRejectedValueOnce({ response: { status: 403 } })
    await click('运行')
    expect(http.post).toHaveBeenCalledWith('/api/me/apps/WORKFLOW/wf-1/run', { input: { question: '申请流程' } }, expect.any(Object))
    expect(http.post).toHaveBeenCalledTimes(1)
    expect(current().find('dialog').exists()).toBe(false)
    expect(current().text()).not.toContain('查询流程')
    expect(current().get('[role=alert]').text()).toContain('不可用')
  })
  it('切换会话时丢弃先前会话迟到的运行结果', async () => {
    await openApps()
    let finish!: (value: unknown) => void
    http.post.mockReturnValueOnce(new Promise(resolve => { finish = resolve }))
    await click('提问')
    await current().get('textarea').setValue('测试')
    await click('提交问题')
    http.get.mockResolvedValueOnce({ data: [] })
    session.value = 'session-two'
    await nextTick()
    finish({ data: { output: '私人数据' } })
    await flushPromises()
    expect(current().text()).not.toContain('私人数据')
    expect(current().find('dialog').exists()).toBe(false)
    expect(current().text()).toContain('暂无可用')
  })
})

describe('独立资源负责人交接', () => {
  const next = { subjectType: 'USER', subjectId: 91, subjectName: '赵明' }
  async function begin() {
    http.get.mockResolvedValueOnce({ data: { ...policy, canTransfer: true } })
      .mockResolvedValueOnce({ data: [team, app, owner, next, { ...next, subjectId: 90 }] })
    wrappers.push(mount(ResourceAccessDialog, { props: { resourceId: policy.id, kind: 'MODEL' }, global }))
    await flushPromises()
    await click('交接负责人')
    expect(current().findAll('option').map(option => option.text())).toEqual(['赵明 #91'])
    expect(current().findAll('button').find(button => button.text() === '核对交接')?.attributes('disabled')).toBeDefined()
    await current().get('select').setValue('91')
    await current().get('textarea').setValue(' 总部接手 ')
    await click('核对交接')
    expect(http.post).not.toHaveBeenCalled()
  }

  it('只有服务端允许才显示交接入口', async () => {
    await openPolicy()
    expect(current().text()).not.toContain('交接负责人')
  })

  it('禁止交给自己、原负责人或团队，并要求核对修订及原因', async () => {
    await begin()
    http.post.mockResolvedValueOnce({ data: { ...policy, revision: 15, ownerUserId: 91 } })
    await click('确认交接')
    expect(http.post).toHaveBeenCalledWith(base + '/transfer',
      { revision: 14, ownerUserId: 80, nextOwnerUserId: 91, reason: '总部接手' }, { errorFeedback: 'local' })
    expect(current().emitted('close')).toHaveLength(1)
    expect(http.put).not.toHaveBeenCalled()
  })

  it('接任结果不一致时必须重新读取，禁止重复提交', async () => {
    await begin()
    http.post.mockResolvedValueOnce({ data: { ...policy, revision: 15, ownerUserId: 92 } })
    await click('确认交接')
    expect(current().text()).toContain('重新读取')
    expect(current().emitted('close')).toBeUndefined()
    await click('确认交接')
    expect(http.post).toHaveBeenCalledOnce()
  })

  it('切换登录后取消尚未确认的交接', async () => {
    await begin()
    session.value = 'changed'
    await nextTick()
    expect(current().text()).not.toContain('确认交接')
    expect(http.post).not.toHaveBeenCalled()
  })
})

describe('停用人员或删除团队前核对影响', () => {
  const resource = { kind: 'MODEL', id: 'chat-42', title: '助手机器人模型' }
  async function impacts(subjectType: 'TEAM' | 'USER') {
    wrappers.push(mount(ResourceImpactPanel, { props: { subjectType, subjectId: 80 }, global }))
    await flushPromises()
    expect(http.get).toHaveBeenCalledWith('/api/platform/resource-access/impacts', {
      params: { subjectType, subjectId: 80 }, errorFeedback: 'local',
    })
  }
  it.each(['USER','TEAM'] as const)('阻止 %s 在交接完成前被移除，退出授权后重新读取', async subjectType => {
    http.get.mockResolvedValueOnce({ data: { resources: [resource], truncated: true } })
    await impacts(subjectType)
    expect(current().text()).toContain('仅显示部分资源')
    expect(current().text()).toContain(subjectType === 'TEAM' ? '撤销该团队' : '逐项交接')
    expect(current().emitted('checked')).not.toContainEqual([true])
    http.get.mockResolvedValueOnce({ data: policy }).mockResolvedValueOnce({ data: [] })
    await click('查看授权')
    expect(http.get).toHaveBeenCalledWith(base, { errorFeedback: 'local' })
    http.get.mockResolvedValueOnce({ data: { resources: [], truncated: false } })
    await click('取消')
    expect(current().emitted('checked')?.slice(-1)[0]).toEqual([true])
    expect(http.post).not.toHaveBeenCalled()
  })
  it('资源核对失败或响应不完整时禁止继续', async () => {
    http.get.mockRejectedValueOnce(new Error()).mockResolvedValueOnce({ data: { resources: [] } })
    await impacts('USER')
    await click('重新检查')
    expect(current().text()).toContain('无法核对')
    expect(current().emitted('checked')).not.toContainEqual([true])
  })
  it('切换目标后不应用上一对象的检查结果', async () => {
    let release!: (value: unknown) => void
    http.get.mockReturnValueOnce(new Promise(resolve => { release = resolve }))
      .mockResolvedValueOnce({ data: { resources: [resource], truncated: false } })
    await impacts('TEAM')
    await current().setProps({ subjectId: 81 })
    release({ data: { resources: [], truncated: false } })
    await flushPromises()
    expect(current().text()).toContain('助手机器人模型')
    expect(current().emitted('checked')).not.toContainEqual([true])
  })
})
