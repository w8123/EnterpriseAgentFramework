import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import ElementPlus from 'element-plus'
import { createMemoryHistory, createRouter } from 'vue-router'
import ProjectMembers from './ProjectMembers.vue'
import ProjectGrantDialog from './personnel/ProjectGrantDialog.vue'
import ProjectRuleDialog from './personnel/ProjectRuleDialog.vue'
import ProjectActionConfirmDialog from './personnel/ProjectActionConfirmDialog.vue'
import {
  PROJECT_ADMIN_ROLE_CODE,
  type ProjectMemberProject,
  type ProjectMembersDetail,
} from './personnel/projectMembers'

const httpMocks = vi.hoisted(() => ({
  get: vi.fn(),
  post: vi.fn(),
}))

vi.mock('@/api/request', () => ({
  controlRequest: {
    get: httpMocks.get,
    post: httpMocks.post,
  },
}))

const sampleProjects: ProjectMemberProject[] = [
  { code: 'erp', name: '集团 ERP' },
  { code: 'crm', name: '客户管理中心' },
]

function createDetailFixture(overrides: Partial<ProjectMembersDetail> = {}): ProjectMembersDetail {
  return {
    platformAdmin: false,
    revision: 'rev-101',
    people: [
      {
        id: 1,
        name: '张明远',
        username: 'zhang.my',
        status: 'ACTIVE',
        appointments: [{ orgId: 11, positionId: 21 }],
        teamIds: [31],
      },
      {
        id: 2,
        name: '林知夏',
        username: 'lin.zx',
        status: 'ACTIVE',
        appointments: [
          { orgId: 11, positionId: 21 },
          { orgId: 12, positionId: 22 },
        ],
        teamIds: [32],
      },
      {
        id: 3,
        name: '周建华',
        username: 'zhou.jh',
        status: 'ACTIVE',
        appointments: [{ orgId: 12, positionId: 22 }],
        teamIds: [31],
      },
    ],
    units: [
      { id: 10, name: '技术中心', kind: 'ORG', parentId: null },
      { id: 11, name: '平台研发部', kind: 'ORG', parentId: 10 },
      { id: 12, name: '业务运营部', kind: 'ORG', parentId: null },
      { id: 21, name: '开发工程师', kind: 'POSITION', parentId: null },
      { id: 22, name: '运营主管', kind: 'POSITION', parentId: null },
      { id: 31, name: 'AI 先锋团队', kind: 'TEAM', parentId: null },
      { id: 32, name: '交付协作团队', kind: 'TEAM', parentId: null },
    ],
    roles: [
      ...(overrides.platformAdmin ? [{ code: PROJECT_ADMIN_ROLE_CODE, name: '项目管理员' }] : []),
      { code: 'PROJECT_EDITOR', name: '项目编辑者' },
      { code: 'PROJECT_VIEWER', name: '项目观察者' },
    ],
    rules: [
      {
        id: 501,
        name: '研发部自动授权',
        orgId: 10,
        positionId: 21,
        teamId: 31,
        includeChildren: true,
        roleCode: 'PROJECT_EDITOR',
        expiresAt: '2027-12-31T23:59:59',
        enabled: true,
        matchedIds: [1],
      },
    ],
    members: [
      {
        userId: 1,
        suspended: false,
        grants: [
          {
            roleCode: 'PROJECT_EDITOR',
            roleName: '项目编辑者',
            source: '研发部自动授权',
            editable: false,
            expiresAt: '2027-12-31T23:59:59',
          },
          {
            roleCode: 'PROJECT_VIEWER',
            roleName: '项目观察者',
            source: 'DIRECT',
            editable: true,
            expiresAt: '2027-06-01T18:00:00',
          },
        ],
      },
      {
        userId: 2,
        suspended: true,
        grants: [
          {
            roleCode: PROJECT_ADMIN_ROLE_CODE,
            roleName: '项目管理员',
            source: 'DIRECT',
            editable: false,
            expiresAt: null,
          },
        ],
      },
    ],
    ...overrides,
  }
}

let wrapper: ReturnType<typeof mount> | undefined

function memberRouter() {
  return createRouter({ history: createMemoryHistory(), routes: [{ path: '/', component: ProjectMembers }] })
}

function mountPage(router = memberRouter()) {
  wrapper = mount(ProjectMembers, {
    attachTo: document.body,
    global: {
      plugins: [ElementPlus, router],
      stubs: {
        LiquidGlassLayer: true,
      },
    },
  })
  return wrapper
}

function findBodyButton(text: string): HTMLButtonElement | undefined {
  return Array.from(document.querySelectorAll('button'))
    .reverse()
    .find((btn) => btn.textContent?.trim() === text) as HTMLButtonElement | undefined
}

async function fillInputByAriaLabel(ariaLabel: string, value: string) {
  const candidates = Array.from(
    document.querySelectorAll(`input[aria-label="${ariaLabel}"], [aria-label="${ariaLabel}"] input`),
  ) as HTMLInputElement[]
  const input = candidates[candidates.length - 1] ?? null
  if (!input) throw new Error(`Input not found: ${ariaLabel}`)
  input.value = value
  input.dispatchEvent(new Event('input', { bubbles: true }))
  await flushPromises()
}

describe('ProjectMembers independent view', () => {
  beforeEach(() => {
    vi.clearAllMocks()
    httpMocks.post.mockResolvedValue({ status: 204, data: undefined })
  })

  afterEach(() => {
    wrapper?.unmount()
    wrapper = undefined
    document.body.innerHTML = ''
  })

  it('loads manageable projects and detail, renders permission sources and 团队 labels without forbidden terms', async () => {
    httpMocks.get.mockImplementation((url: string) => {
      if (url === '/api/platform/project-members') {
        return Promise.resolve({ data: sampleProjects })
      }
      if (url === '/api/platform/project-members/detail') {
        return Promise.resolve({ data: createDetailFixture() })
      }
      return Promise.reject(new Error(`Unexpected URL ${url}`))
    })

    mountPage()
    await flushPromises()

    expect(httpMocks.get).toHaveBeenNthCalledWith(
      1,
      '/api/platform/project-members',
      expect.any(Object),
    )
    expect(httpMocks.get).toHaveBeenNthCalledWith(
      2,
      '/api/platform/project-members/detail',
      expect.objectContaining({ params: { projectCode: 'erp' } }),
    )

    const text = document.body.textContent ?? ''
    expect(text).toContain('项目成员')
    expect(text).toContain('张明远')
    expect(text).toContain('直接授权')
    expect(text).toContain('规则：研发部自动授权')
    expect(text).toContain('团队：AI 先锋团队')
    expect(text).toContain('已暂停')
    expect(text).not.toContain('用户组')
    expect(text).not.toContain('租户')
  })

  it('follows a valid deep link, rechecks query changes and refuses a revoked project', async () => {
    const router = memberRouter()
    await router.push('/?projectCode=crm')
    let projects = sampleProjects
    httpMocks.get.mockImplementation(async (url: string) =>
      ({ data: url === '/api/platform/project-members' ? projects : createDetailFixture() }))
    mountPage(router)
    await flushPromises()
    expect(httpMocks.get.mock.calls[1][1].params.projectCode).toBe('crm')
    await router.push('/?projectCode=erp')
    await flushPromises()
    expect(httpMocks.get.mock.calls[2][1].params.projectCode).toBe('erp')
    findBodyButton('添加成员')!.click()
    await flushPromises()
    projects = [sampleProjects[1]]
    ;(document.querySelector('button[aria-label="刷新项目成员"]') as HTMLButtonElement).click()
    await flushPromises()
    expect(wrapper!.text()).toContain('请重新选择项目')
    expect(wrapper!.findComponent(ProjectGrantDialog).props('modelValue')).toBe(false)
    expect(httpMocks.get).toHaveBeenCalledTimes(4)
    expect(httpMocks.post).not.toHaveBeenCalled()
  })

  it.each(['7', '', 'erp&projectCode=crm'])('never defaults an invalid project request %s', async code => {
    const router = memberRouter()
    await router.push('/?projectCode=' + code)
    httpMocks.get.mockResolvedValueOnce({ data: sampleProjects })
    mountPage(router)
    await flushPromises()
    expect(wrapper!.text()).toContain('请重新选择项目')
    expect(httpMocks.get).toHaveBeenCalledTimes(1)
    expect(httpMocks.post).not.toHaveBeenCalled()
  })

  it('does not recalculate persisted rules without a server match list', async () => {
    const detail = createDetailFixture()
    Reflect.deleteProperty(detail.rules[0], 'matchedIds')
    httpMocks.get.mockResolvedValueOnce({ data: sampleProjects }).mockResolvedValueOnce({ data: detail })
    mountPage()
    await flushPromises()
    expect(wrapper!.text()).toContain('缺少匹配名单')
    expect(wrapper!.text()).not.toContain('张明远')
  })

  it('discards stale detail response and closes pending dialog when switching project', async () => {
    let resolveErp!: (value: { data: ProjectMembersDetail }) => void
    const pendingErp = new Promise<{ data: ProjectMembersDetail }>((resolve) => {
      resolveErp = resolve
    })
    const crmDetail = createDetailFixture({
      revision: 'rev-crm',
      members: [
        {
          userId: 3,
          suspended: false,
          grants: [
            {
              roleCode: 'PROJECT_VIEWER',
              roleName: '项目观察者',
              source: 'DIRECT',
              editable: true,
              expiresAt: null,
            },
          ],
        },
      ],
    })

    let erpCallCount = 0
    httpMocks.get.mockImplementation((url: string, config?: { params?: { projectCode?: string } }) => {
      if (url === '/api/platform/project-members') {
        return Promise.resolve({ data: sampleProjects })
      }
      if (config?.params?.projectCode === 'erp') {
        erpCallCount += 1
        return erpCallCount === 1 ? Promise.resolve({ data: createDetailFixture() }) : pendingErp
      }
      if (config?.params?.projectCode === 'crm') {
        return Promise.resolve({ data: crmDetail })
      }
      return Promise.reject(new Error('unexpected request'))
    })

    mountPage()
    await flushPromises()

    // 打开添加成员弹窗
    findBodyButton('添加成员')!.click()
    await flushPromises()
    expect(wrapper!.findComponent(ProjectGrantDialog).props('modelValue')).toBe(true)

    // 触发一次 erp 慢刷新后立刻切换到 crm
    ;(document.querySelector('button[aria-label="刷新项目成员"]') as HTMLButtonElement).click()
    // 切换项目到 crm
    const projectSwitcher = wrapper!.find('.project-switcher').findComponent({ name: 'ElSelect' })
    projectSwitcher.vm.$emit('update:modelValue', 'crm')
    await flushPromises()

    // 旧项目弹窗已被自动关闭
    expect(wrapper!.findComponent(ProjectGrantDialog).props('modelValue')).toBe(false)
    expect(document.body.textContent).toContain('周建华')

    // 旧项目 erp 的慢响应晚到，不应覆盖当前 crm 数据
    resolveErp({ data: createDetailFixture({ revision: 'stale-erp' }) })
    await flushPromises()
    expect(document.body.textContent).toContain('crm')
    expect(document.body.textContent).toContain('周建华')
    expect(wrapper!.find('.project-members-workbench').text()).not.toContain('张明远')
  })

  it('adds a directory person directly with local yyyy-MM-ddTHH:mm:ss expiration and restricts PROJECT_ADMIN to platformAdmin', async () => {
    let currentDetail = createDetailFixture({ platformAdmin: false, revision: 'rev-1' })
    httpMocks.get.mockImplementation((url: string) => {
      if (url === '/api/platform/project-members') return Promise.resolve({ data: sampleProjects })
      return Promise.resolve({ data: currentDetail })
    })

    mountPage()
    await flushPromises()

    findBodyButton('添加成员')!.click()
    await flushPromises()

    const grantDialog = wrapper!.findComponent(ProjectGrantDialog)
    const selects = grantDialog.findAllComponents({ name: 'ElSelect' })
    // 非平台管理员默认不选中 PROJECT_ADMIN，且强行设置 PROJECT_ADMIN 会被拦截
    selects[0].vm.$emit('update:modelValue', 3)
    selects[1].vm.$emit('update:modelValue', PROJECT_ADMIN_ROLE_CODE)
    await flushPromises()
    await fillInputByAriaLabel('变更原因', '尝试越权授予管理员')
    findBodyButton('确认添加')!.click()
    await flushPromises()

    expect(httpMocks.post).not.toHaveBeenCalled()
    expect(document.body.textContent).toContain(`当前人员无权直接授予 ${PROJECT_ADMIN_ROLE_CODE}`)

    // 改为合法可授予角色 PROJECT_EDITOR 并设置过期时间
    selects[1].vm.$emit('update:modelValue', 'PROJECT_EDITOR')
    const datePicker = grantDialog.findComponent({ name: 'ElDatePicker' })
    datePicker.vm.$emit('update:modelValue', '2027-09-01 18:30')
    await flushPromises()
    await fillInputByAriaLabel('变更原因', '新功能联合开发')
    findBodyButton('确认添加')!.click()
    await flushPromises()
    expect(httpMocks.post).not.toHaveBeenCalled()
    expect(document.body.textContent).toContain('授权期限无效')
    datePicker.vm.$emit('update:modelValue', '2027-09-01T18:30:00')
    await flushPromises()
    currentDetail = createDetailFixture({ platformAdmin: true, revision: 'rev-2' })
    findBodyButton('确认添加')!.click()
    await flushPromises()

    expect(httpMocks.post).toHaveBeenCalledWith(
      '/api/platform/project-members/change',
      {
        projectCode: 'erp',
        revision: 'rev-1',
        reason: '新功能联合开发',
        action: 'ADD',
        userId: 3,
        roleCode: 'PROJECT_EDITOR',
        expiresAt: '2027-09-01T18:30:00',
      },
      undefined,
    )

    // 204 刷新后当前为 platformAdmin=true，允许授予 PROJECT_ADMIN
    findBodyButton('添加成员')!.click()
    await flushPromises()
    const adminSelects = wrapper!.findComponent(ProjectGrantDialog).findAllComponents({ name: 'ElSelect' })
    adminSelects[0].vm.$emit('update:modelValue', 3)
    adminSelects[1].vm.$emit('update:modelValue', PROJECT_ADMIN_ROLE_CODE)
    await flushPromises()
    await fillInputByAriaLabel('变更原因', '任命项目负责人')
    findBodyButton('确认添加')!.click()
    await flushPromises()

    expect(httpMocks.post).toHaveBeenLastCalledWith(
      '/api/platform/project-members/change',
      {
        projectCode: 'erp',
        revision: 'rev-2',
        reason: '任命项目负责人',
        action: 'ADD',
        userId: 3,
        roleCode: PROJECT_ADMIN_ROLE_CODE,
        expiresAt: null,
      },
      undefined,
    )
  })

  it('keeps other project administrators read-only for delegated administrators', async () => {
    httpMocks.get.mockImplementation((url: string) => Promise.resolve({
      data: url === '/api/platform/project-members' ? sampleProjects : createDetailFixture(),
    }))
    mountPage()
    await flushPromises()
    expect(document.body.textContent).toContain('仅平台管理员可调整')
    expect(findBodyButton('恢复访问')).toBeUndefined()
    expect(findBodyButton('暂停访问')).toBeDefined()
  })

  it('removes editable direct grants and supports suspending and resuming member access', async () => {
    httpMocks.get.mockImplementation((url: string) => {
      if (url === '/api/platform/project-members') return Promise.resolve({ data: sampleProjects })
      return Promise.resolve({ data: createDetailFixture({ revision: 'rev-10', platformAdmin: true }) })
    })

    mountPage()
    await flushPromises()

    // 规则生成的非 editable 授权不渲染快捷移除按钮，仅可编辑直接授权渲染移除按钮
    expect(document.querySelector('button[aria-label="移除 张明远 的直接角色 项目编辑者"]')).toBeNull()
    const quickRemoveBtn = document.querySelector(
      'button[aria-label="移除 张明远 的直接角色 项目观察者"]',
    ) as HTMLButtonElement
    expect(quickRemoveBtn).not.toBeNull()

    quickRemoveBtn.click()
    await flushPromises()
    expect(wrapper!.findComponent(ProjectActionConfirmDialog).props('modelValue')).toBe(true)

    await fillInputByAriaLabel('确认变更原因', '运营职责移交完成')
    findBodyButton('确认移除')!.click()
    await flushPromises()

    expect(httpMocks.post).toHaveBeenCalledWith(
      '/api/platform/project-members/change',
      {
        projectCode: 'erp',
        revision: 'rev-10',
        reason: '运营职责移交完成',
        action: 'REMOVE',
        userId: 1,
        roleCode: 'PROJECT_VIEWER',
      },
      undefined,
    )

    // 暂停张明远(userId=1)
    findBodyButton('暂停访问')!.click()
    await flushPromises()
    await fillInputByAriaLabel('确认变更原因', '外派期间临时冻结')
    findBodyButton('确认暂停')!.click()
    await flushPromises()

    expect(httpMocks.post).toHaveBeenCalledWith(
      '/api/platform/project-members/change',
      {
        projectCode: 'erp',
        revision: 'rev-10',
        reason: '外派期间临时冻结',
        action: 'SUSPEND',
        userId: 1,
      },
      undefined,
    )

    // 恢复林知夏(userId=2)
    findBodyButton('恢复访问')!.click()
    await flushPromises()
    await fillInputByAriaLabel('确认变更原因', '返岗恢复项目权限')
    findBodyButton('确认恢复')!.click()
    await flushPromises()

    expect(httpMocks.post).toHaveBeenCalledWith(
      '/api/platform/project-members/change',
      {
        projectCode: 'erp',
        revision: 'rev-10',
        reason: '返岗恢复项目权限',
        action: 'RESUME',
        userId: 2,
      },
      undefined,
    )

    // 打开张明远(userId=1)的「调整角色」弹窗，验证从管理弹窗内移除可编辑角色
    const manageButtons = Array.from(document.querySelectorAll('button')).filter(
      (btn) => btn.textContent?.trim() === '调整角色',
    ) as HTMLButtonElement[]
    manageButtons[0].click()
    await flushPromises()

    expect(document.body.textContent).toContain('调整项目角色 · 张明远')
    expect(document.body.textContent).toContain('由自动规则管理')
    await fillInputByAriaLabel('变更原因', '调整直接授权角色')
    findBodyButton('移除角色')!.click()
    await flushPromises()

    expect(httpMocks.post).toHaveBeenLastCalledWith(
      '/api/platform/project-members/change',
      {
        projectCode: 'erp',
        revision: 'rev-10',
        reason: '调整直接授权角色',
        action: 'REMOVE',
        userId: 1,
        roleCode: 'PROJECT_VIEWER',
      },
      undefined,
    )
  })

  it('previews matched people, creates rule without id, edits rule with id, and toggles rule status', async () => {
    httpMocks.get.mockImplementation((url: string) => {
      if (url === '/api/platform/project-members') return Promise.resolve({ data: sampleProjects })
      return Promise.resolve({ data: createDetailFixture({
        revision: 'rev-20', platformAdmin: true,
        roles: [...createDetailFixture().roles, { code: 'DEVELOPER', name: '开发人员' }, { code: 'MANAGER', name: '管理人员' }],
      }) })
    })

    mountPage()
    await flushPromises()

    // 切换到自动授权规则标签页
    wrapper!.findComponent({ name: 'ElTabs' }).vm.$emit('update:modelValue', 'rules')
    await flushPromises()

    expect(document.body.textContent).toContain('研发部自动授权')
    expect(document.body.textContent).toContain('技术中心（含下级） ＋ 开发工程师 ＋ 团队：AI 先锋团队')

    // 点击匹配人数预览已保存规则的匹配人员
    const previewBtn = document.querySelector(
      'button[aria-label="查看规则 研发部自动授权 的匹配人员"]',
    ) as HTMLButtonElement
    previewBtn.click()
    await flushPromises()
    expect(document.body.textContent).toContain('研发部自动授权 · 匹配人员')
    findBodyButton('关闭')!.click()
    await flushPromises()

    // 新建规则：验证实时匹配预览与无 id 提交
    findBodyButton('新建规则')!.click()
    await flushPromises()

    const ruleDialog = wrapper!.findComponent(ProjectRuleDialog)
    await fillInputByAriaLabel('规则名称', '技术中心与先锋团队联合规则')

    // ElSelect 顺序：[0]=授予项目角色, [1]=组织, [2]=岗位, [3]=团队
    const ruleSelects = ruleDialog.findAllComponents({ name: 'ElSelect' })
    expect(ruleSelects[0].findAllComponents({ name: 'ElOption' }).map(option => option.props('value')))
      .toEqual(['PROJECT_EDITOR', 'PROJECT_VIEWER'])
    ruleSelects[0].vm.$emit('update:modelValue', 'PROJECT_VIEWER')
    ruleSelects[1].vm.$emit('update:modelValue', 10) // 技术中心（默认含下级 11）
    ruleSelects[2].vm.$emit('update:modelValue', 21) // 开发工程师（同一条任职匹配 id=1 和 id=2）
    await flushPromises()
    expect(document.body.textContent).toContain('匹配 2 人')

    // 再叠加团队 31（AI 先锋团队），仅张明远(id=1)同时满足
    ruleSelects[3].vm.$emit('update:modelValue', 31)
    const ruleDatePicker = ruleDialog.findComponent({ name: 'ElDatePicker' })
    ruleDatePicker.vm.$emit('update:modelValue', '2027-10-01T12:00:00')
    await flushPromises()
    expect(document.body.textContent).toContain('匹配 1 人')

    await fillInputByAriaLabel('规则变更原因', '按组织岗位与团队自动开通')
    findBodyButton('创建规则')!.click()
    await flushPromises()

    const createCallBody = httpMocks.post.mock.calls[0][1]
    expect(createCallBody.action).toBe('RULE')
    expect(createCallBody.projectCode).toBe('erp')
    expect(createCallBody.revision).toBe('rev-20')
    expect(createCallBody.reason).toBe('按组织岗位与团队自动开通')
    expect('id' in createCallBody.rule).toBe(false)
    expect(createCallBody.rule).toEqual({
      name: '技术中心与先锋团队联合规则',
      orgId: 10,
      positionId: 21,
      teamId: 31,
      includeChildren: true,
      roleCode: 'PROJECT_VIEWER',
      expiresAt: '2027-10-01T12:00:00',
      enabled: true,
    })

    // 编辑已有规则（保留 id: 501）
    findBodyButton('编辑')!.click()
    await flushPromises()
    await fillInputByAriaLabel('规则名称', '研发部自动授权（已更新）')
    await fillInputByAriaLabel('规则变更原因', '调整规则命名')
    findBodyButton('保存规则')!.click()
    await flushPromises()

    expect(httpMocks.post).toHaveBeenNthCalledWith(
      2,
      '/api/platform/project-members/change',
      expect.objectContaining({
        action: 'RULE',
        reason: '调整规则命名',
        rule: expect.objectContaining({
          id: 501,
          name: '研发部自动授权（已更新）',
        }),
      }),
      undefined,
    )

    // 停用已有规则
    findBodyButton('停用')!.click()
    await flushPromises()
    await fillInputByAriaLabel('确认变更原因', '阶段项目封版暂停自动扩权')
    findBodyButton('确认停用')!.click()
    await flushPromises()

    expect(httpMocks.post).toHaveBeenNthCalledWith(
      3,
      '/api/platform/project-members/change',
      expect.objectContaining({
        action: 'RULE',
        reason: '阶段项目封版暂停自动扩权',
        rule: expect.objectContaining({
          id: 501,
          enabled: false,
        }),
      }),
      undefined,
    )
  })

  it('displays empty state when no manageable projects exist and inline recovery on load error', async () => {
    httpMocks.get.mockRejectedValueOnce(new Error('服务暂时不可达'))
    mountPage()
    await flushPromises()

    expect(document.body.textContent).toContain('可管理项目列表加载失败')
    expect(document.body.textContent).toContain('服务暂时不可达')

    httpMocks.get.mockResolvedValueOnce({ data: [] })
    findBodyButton('重试')!.click()
    await flushPromises()

    expect(document.body.textContent).toContain('暂无可管理的项目')
  })
})
